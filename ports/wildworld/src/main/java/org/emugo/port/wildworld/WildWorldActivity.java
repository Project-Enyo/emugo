package org.emugo.port.wildworld;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.BatteryManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.widget.FrameLayout;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.emugo.port.SdlPortActivity;
import org.emugo.shared.NdsRom;

/**
 * Animal Crossing: Wild World on melonDS, from the player's own ROM. On a device with two displays
 * each screen of the DS gets one; which layout is on is up to the native half (screens.cpp).
 */
public final class WildWorldActivity extends SdlPortActivity {
  static {
    System.loadLibrary("emugo_wildworld");
  }

  /** Europe, the US and Japan. */
  private static final List<String> SUPPORTED = Arrays.asList("ADMP", "ADME", "ADMJ");
  /** The languages of the DS as it numbers them, from 0. */
  private static final List<String> LANGUAGES = Arrays.asList("ja", "en", "fr", "de", "it", "es");

  private static WildWorldActivity current;
  private String gameCode = "";
  private DisplayManager displays;
  private SecondScreen second;
  private boolean wantsSecond = true, resumed;
  /** The picture's place, as parts of the screen. */
  private volatile RectF picture = new RectF(0, 0, 1, 1);

  private final DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
    @Override
    public void onDisplayAdded(int id) {
      showSecond();
    }

    @Override
    public void onDisplayRemoved(int id) {
      showSecond();
    }

    @Override
    public void onDisplayChanged(int id) {
      showSecond();
    }
  };

  /** The game has a warning of its own for a low battery, and it comes when Android's does. */
  private final BroadcastReceiver battery = new BroadcastReceiver() {
    @Override
    public void onReceive(Context context, Intent intent) {
      nativeBattery(intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
          && intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0);
    }
  };

  /** Others may be visiting. */
  @Override
  protected boolean worksUnseen() {
    return true;
  }

  @Override
  protected void onCreate(Bundle state) {
    current = this;
    nativeInit();
    displays = getSystemService(DisplayManager.class);
    displays.registerDisplayListener(listener, null);
    clipboard = getSystemService(ClipboardManager.class);
    clipboard.addPrimaryClipChangedListener(clipListener);
    registerReceiver(battery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    super.onCreate(state);
  }

  @Override
  protected void onDestroy() {
    displays.unregisterDisplayListener(listener);
    clipboard.removePrimaryClipChangedListener(clipListener);
    unregisterReceiver(battery);
    super.onDestroy();
  }

  /** On a screen that has about this shape the space beside the picture is only there for moments, between two scenes. */
  @Override
  protected boolean mayHaveBorders() {
    return screenShape() > 0;
  }

  // ---- Clipboard ----
  private static final Charset WESTERN = Charset.forName("windows-1252");
  /** Passwords are marked with it, on all versions of Android that know it. */
  private static final String SENSITIVE = "android.content.extra.IS_SENSITIVE";
  private ClipboardManager clipboard;
  private static volatile boolean clipIsNew = true;
  private final ClipboardManager.OnPrimaryClipChangedListener clipListener = () -> clipIsNew = true;

  @Override
  public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    // Android tells and shows it only to the app in front.
    if (focused) clipIsNew = true;
  }

  /** Called from C++ while one of the game's keyboards is open: the text to paste, or null if it is the same as before. */
  @SuppressWarnings("unused")
  private static byte[] newClip() {
    WildWorldActivity activity = current;
    if (!clipIsNew || activity == null) return null;
    clipIsNew = false;
    try {
      ClipDescription about = activity.clipboard.getPrimaryClipDescription();
      if (about == null || !about.hasMimeType("text/*")
          || (about.getExtras() != null && about.getExtras().getBoolean(SENSITIVE))) return new byte[0];
      ClipData clip = activity.clipboard.getPrimaryClip();
      CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
      if (text == null) return new byte[0];
      // The longest letter has 192 characters.
      String some = text.subSequence(0, Math.min(text.length(), 1000)).toString();
      ByteBuffer out = WESTERN.newEncoder().onUnmappableCharacter(CodingErrorAction.IGNORE)
          .onMalformedInput(CodingErrorAction.IGNORE)
          .encode(CharBuffer.wrap(Normalizer.normalize(some, Normalizer.Form.NFC)));
      byte[] bytes = new byte[out.remaining()];
      out.get(bytes);
      return bytes;
    } catch (CharacterCodingException | RuntimeException e) {
      Log.w("EmuGo-game", "Clipboard", e);
      return new byte[0];
    }
  }

  /** Called from C++ when something was copied in the game. */
  @SuppressWarnings("unused")
  private static void copyText(byte[] text) {
    WildWorldActivity activity = current;
    if (activity == null) return;
    try {
      activity.clipboard.setPrimaryClip(ClipData.newPlainText(null, new String(text, WESTERN)));
    } catch (RuntimeException e) {
      Log.w("EmuGo-game", "Clipboard", e);
    }
  }

  // ---- Start and title ----
  /** The kinds of pictures, as in screens.h. */
  private static final int LOGO = 0, COPYRIGHT = 1, TOUCH = 2, SPLASH = 3, DELUXE = 4;
  /** Pixels per pixel of the DS: enough for a display with 1440 lines. */
  private static final int TEXT_SCALE = 8;
  /** What the European game says, in the order of LANGUAGES. */
  private static final String[] TOUCH_TEXTS = {null, "TOUCH TO START", "TOUCHE POUR COMMENCER",
      "Bitte Bildschirm berühren.", "TOCCA PER INIZIARE", "TOCA PARA EMPEZAR"};

  /** Draws in full sharpness what the game only has as pictures with the DS's few pixels. */
  private void makeArt(int language) {
    if (gameCode.equals("ADMJ")) return; // it has a logo of its own
    try (InputStream in = getAssets().open("title.png")) {
      Bitmap logo = BitmapFactory.decodeStream(in);
      send(LOGO, logo, logo.getHeight() / 157f);
    } catch (IOException e) {
      Log.w("EmuGo-game", "Logo", e);
      return;
    }
    try (InputStream in = getAssets().open("deluxe.png")) {
      Bitmap deluxe = BitmapFactory.decodeStream(in);
      send(DELUXE, deluxe, deluxe.getHeight() / 22f);
    } catch (IOException e) {
      Log.w("EmuGo-game", "Deluxe", e);
    }
    if (!gameCode.equals("ADMP")) return; // the others' texts are not known
    Typeface bold = Typeface.createFromAsset(getAssets(), "fonts/nunito-bold.ttf");
    send(COPYRIGHT, text(bold, 14, 0xFFFFF8E0, 0xFF8A4A12, 16, "©2005-2006 Nintendo", "Mod by koyu"), TEXT_SCALE);
    send(SPLASH, text(bold, 13.2f, 0xFFF0F0F0, 0, 15.3f, "All Rights, including the",
        "copyrights of Game, Scenario,", "Music and Program, reserved", "by NINTENDO."), TEXT_SCALE);
    if (TOUCH_TEXTS[language] != null)
      send(TOUCH, text(bold, 14, 0xFFF8E860, 0xFF7A4808, 0, TOUCH_TEXTS[language]), TEXT_SCALE);
  }

  private static Bitmap text(Typeface font, float size, int fill, int outline, float step, String... lines) {
    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    paint.setTypeface(font);
    paint.setTextSize(size * TEXT_SCALE);
    paint.setTextAlign(Paint.Align.CENTER);
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setStrokeWidth(3.2f * TEXT_SCALE);
    float width = 0;
    for (String line : lines) width = Math.max(width, paint.measureText(line));
    // The capitals are in the middle, as the game has them.
    float capitals = size * TEXT_SCALE * 0.705f, border = 5 * TEXT_SCALE;
    float height = capitals + (lines.length - 1) * step * TEXT_SCALE + border * 2;
    Bitmap out = Bitmap.createBitmap((int) Math.ceil(width + border * 2), (int) Math.ceil(height),
        Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    for (int pass = outline == 0 ? 1 : 0; pass < 2; pass++) {
      paint.setStyle(pass == 0 ? Paint.Style.FILL_AND_STROKE : Paint.Style.FILL);
      paint.setColor(pass == 0 ? outline : fill);
      for (int i = 0; i < lines.length; i++)
        canvas.drawText(lines[i], out.getWidth() / 2f, border + capitals + i * step * TEXT_SCALE, paint);
    }
    return out;
  }

  // ---- Letters ----
  /** A letter's cell in pixels of the DS, as in screens.cpp, and how many pixels one of them has. */
  private static final int CELL = 24, CELL_BORDER = 3, FONT_SCALE = 5, PER_ROW = 16;
  private static final float BASELINE = 13;

  /** How the letters of one of the game's fonts are drawn, in pixels of the DS. */
  private record Style(String font, float size, float width, float outline) {}

  /**
   * As in letters.h. The game's capitals are nine rows high and stand on the end of the 13th. At this width our
   * letters take as much room as the game's on average, and the outline makes them as strong as its lines.
   */
  private static final Style[] STYLES = {
      new Style("nunito", 12.8f, 0.86f, 0.35f), // texts
      new Style("nunito", 12.8f, 1, 0.35f), // keys
      new Style("nunito-bold", 16, 0.95f, 0.5f), // the date
      new Style("nunito", 10.5f, 1.1f, 0.35f), // the time
      new Style("nunito-bold", 9.4f, 0.95f, 0), // the buttons beside the keys
      new Style("nunito-bold", 6.6f, 0.9f, 0), // keys with a word
      new Style("nunito-bold", 16.8f, 0.72f, 0.4f), // the money in the inventory
      new Style("nunito-bold", 9.6f, 0.95f, 0), // the day of the week
      new Style("nunito-bold", 14, 0.9f, 0.2f), // the pages of the list of friends
  };
  /** Pictures that can be typed, in the order of letters.cpp. */
  private static final String[] SIGNS = {"text_note", "text_drop", "text_star", "text_heart"};
  private static final int SIGN = 0xE010;
  private static final float SIGN_INK = 9, SIGN_WIDTH = 10;
  private static final int CAPS = 0xE000, SHIFT = 0xE001, LABEL = 4, WORD = 5, DAY = 7;
  /** The clock shows them cut out of a disc. The order of the languages is the one of letters.cpp. */
  private static final String[][] DAYS = {
      {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"},
      {"Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.", "So."},
      {"Lun", "Mar", "Mer", "Jeu", "Ven", "Sam", "Dim"},
      {"Lun", "Mar", "Mer", "Gio", "Ven", "Sab", "Dom"},
      {"Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom"},
  };
  private static final float DISC = 8, DAY_WIDTH = 13.4f;

  /** Called from C++: draws the letters of the game's fonts in the shapes of ours. Each is its style and its code. */
  @SuppressWarnings("unused")
  private static void drawFont(int[] codes) {
    int rows = (codes.length + PER_ROW - 1) / PER_ROW;
    Bitmap out = Bitmap.createBitmap(PER_ROW * CELL * FONT_SCALE, rows * CELL * FONT_SCALE, Bitmap.Config.ALPHA_8);
    Canvas canvas = new Canvas(out);
    Paint[] paints = new Paint[STYLES.length];
    for (int i = 0; i < paints.length; i++) {
      Style style = STYLES[i];
      Paint paint = paints[i] = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.LINEAR_TEXT_FLAG);
      paint.setTypeface(Typeface.createFromAsset(current.getAssets(), "fonts/" + style.font + ".ttf"));
      paint.setTextSize(style.size * FONT_SCALE);
      paint.setTextScaleX(style.width);
      paint.setStrokeJoin(Paint.Join.ROUND);
      if (style.outline > 0) paint.setStyle(Paint.Style.FILL_AND_STROKE);
      paint.setStrokeWidth(style.outline * FONT_SCALE);
    }
    float[] shapes = new float[codes.length * 3];
    android.graphics.Path path = new android.graphics.Path();
    RectF box = new RectF();
    for (int i = 0; i < codes.length; i++) {
      int code = codes[i] & 0xFFFF, kind = codes[i] >> 16;
      if (code >= SIGN) {
        try (InputStream in = current.getAssets().open("ui/" + SIGNS[code - SIGN] + ".svg")) {
          new Svg(in).draw(canvas, (i % PER_ROW * CELL + CELL_BORDER) * FONT_SCALE, (i / PER_ROW * CELL + CELL_BORDER) * FONT_SCALE, FONT_SCALE);
        } catch (IOException e) {
          Log.w("EmuGo-game", "No sign in the font", e);
        }
        shapes[i * 3 + 1] = SIGN_INK;
        shapes[i * 3 + 2] = SIGN_WIDTH;
        continue;
      }
      String letter = kind == 0 || kind == LABEL ? new String(new byte[] {(byte) code}, WESTERN) : String.valueOf((char) code);
      if (code == CAPS || code == SHIFT) {
        letter = code == CAPS ? "CAPS" : "SHIFT";
        kind = WORD;
      }
      Paint paint = paints[kind];
      if (kind == DAY) {
        float x = (i % PER_ROW * CELL + CELL_BORDER + DISC) * FONT_SCALE, y = (i / PER_ROW * CELL + CELL_BORDER + DISC) * FONT_SCALE;
        paint.setXfermode(null);
        canvas.drawCircle(x, y, DISC * FONT_SCALE, paint);
        letter = DAYS[code / 8][code % 8];
        float full = paint.getTextScaleX(), wide = paint.measureText(letter);
        paint.setTextScaleX(full * Math.min(1, DAY_WIDTH * FONT_SCALE / wide));
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        canvas.drawText(letter, x - paint.measureText(letter) / 2, y + STYLES[kind].size * 0.35f * FONT_SCALE, paint);
        paint.setTextScaleX(full);
        shapes[i * 3 + 1] = shapes[i * 3 + 2] = DISC * 2;
        continue;
      }
      canvas.drawText(letter, (i % PER_ROW * CELL + CELL_BORDER) * FONT_SCALE,
          (i / PER_ROW * CELL + CELL_BORDER + BASELINE) * FONT_SCALE, paint);
      paint.getTextPath(letter, 0, letter.length(), 0, 0, path);
      path.computeBounds(box, true);
      float outline = STYLES[kind].outline / 2;
      shapes[i * 3] = box.left / FONT_SCALE - outline;
      shapes[i * 3 + 1] = box.right / FONT_SCALE + outline;
      shapes[i * 3 + 2] = paint.measureText(letter) / FONT_SCALE;
    }
    ByteBuffer pixels = ByteBuffer.allocateDirect(out.getByteCount());
    out.copyPixelsToBuffer(pixels);
    nativeFont(pixels, out.getRowBytes(), out.getHeight(), shapes);
  }

  /** Speech bubbles and what is on them, in the order of shapes.h. They are pictures of our own. */
  private static final String[] SHAPES = {"bubble", "name", "box", "arrow", "disc", "wheel", "button", "buttons", "pen", "feather",
      "signal3", "signal2", "signal1", "signal0",
      "fill", "resetti", "butterfly", "end"};

  /** Pixels for one of the DS, and how many of its pixels are between two of them. */
  private static final int SHAPE_SCALE = 6;

  private static final int SHAPE_GAP = 2;

  /** Called by the native half on the game's thread. */
  @SuppressWarnings("unused")
  private static void drawShapes() throws IOException {
    Svg[] all = new Svg[SHAPES.length];
    float width = 0;
    float row = 0;
    float high = 0;
    for (int i = 0; i < all.length; i++) {
      try (InputStream in = current.getAssets().open("ui/" + SHAPES[i] + ".svg")) {
        all[i] = new Svg(in);
      }
      // The bubble above, the others beside each other below it.
      if (i > 0) {
        row += all[i].width + SHAPE_GAP;
        high = Math.max(high, all[i].height);
      }
      width = Math.max(all[0].width, row);
    }
    float height = all[0].height + SHAPE_GAP + high;
    Bitmap out = Bitmap.createBitmap((int) Math.ceil(width) * SHAPE_SCALE, (int) Math.ceil(height) * SHAPE_SCALE, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    float[] cells = new float[all.length * 4];
    float x = 0;
    for (int i = 0; i < all.length; i++) {
      float y = i == 0 ? 0 : all[0].height + SHAPE_GAP;
      all[i].draw(canvas, x * SHAPE_SCALE, y * SHAPE_SCALE, SHAPE_SCALE);
      cells[i * 4] = x * SHAPE_SCALE / out.getWidth();
      cells[i * 4 + 1] = y * SHAPE_SCALE / out.getHeight();
      cells[i * 4 + 2] = all[i].width * SHAPE_SCALE / out.getWidth();
      cells[i * 4 + 3] = all[i].height * SHAPE_SCALE / out.getHeight();
      if (i > 0) x += all[i].width + SHAPE_GAP;
    }
    ByteBuffer pixels = ByteBuffer.allocateDirect(out.getByteCount());
    out.copyPixelsToBuffer(pixels);
    nativeShapes(pixels, out.getWidth(), out.getHeight(), cells);
    sendPictures();
  }

  /** What is drawn in place of the DS's own pictures in the menus. What is not among these is traced (trace.cpp). */
  private static void sendPictures() throws IOException {
    for (String name : nativePictures(false)) {
      Svg svg;
      try (InputStream in = current.getAssets().open("ui/" + name + ".svg")) {
        svg = new Svg(in);
      }
      Bitmap picture = Bitmap.createBitmap((int) svg.width * SHAPE_SCALE, (int) svg.height * SHAPE_SCALE, Bitmap.Config.ARGB_8888);
      svg.draw(new Canvas(picture), 0, 0, SHAPE_SCALE);
      send(false, name, picture);
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inScaled = false;
    for (String name : nativePictures(true)) {
      try (InputStream in = current.getAssets().open("icons/" + name + ".png")) {
        Bitmap picture = BitmapFactory.decodeStream(in, null, options);
        if (picture == null) {
          throw new IOException("Not a picture: " + name);
        }
        send(true, name, picture);
      }
    }
  }

  private static void send(boolean item, String name, Bitmap picture) {
    ByteBuffer pixels = ByteBuffer.allocateDirect(picture.getByteCount());
    picture.copyPixelsToBuffer(pixels);
    nativePicture(item, name, pixels, picture.getWidth(), picture.getHeight());
    picture.recycle();
  }

  private static void send(int kind, Bitmap picture, float unit) {
    ByteBuffer pixels = ByteBuffer.allocateDirect(picture.getByteCount());
    picture.copyPixelsToBuffer(pixels);
    nativeArt(kind, pixels, picture.getWidth(), picture.getHeight(), unit);
  }

  // ---- Files ----
  /** Not used: EmuGo! names the ROM itself. */
  @Override
  protected String[] markers() {
    return new String[0];
  }

  @Override
  protected boolean wanted(String path) {
    return true;
  }

  private static File rom(File files) throws IOException {
    File[] roms = files.listFiles();
    if (roms == null || roms.length != 1) throw new IOException("ROM");
    return roms[0];
  }

  private File unpacked() {
    return new File(getFilesDir(), "game.nds");
  }

  @Override
  protected void prepareGame(File files) throws Exception {
    File rom = rom(files);
    try (InputStream in = new FileInputStream(rom)) {
      gameCode = String.valueOf(NdsRom.gameCode(in, rom.getName()));
      if (!SUPPORTED.contains(gameCode))
        throw new IOException(localized(R.string.unsupported_rom));
    }
    Path game = unpacked().toPath();
    if (!NdsRom.isZip(rom.getName())) {
      Files.deleteIfExists(game);
      return;
    }
    if (Files.exists(game) && Files.getLastModifiedTime(game).toMillis() >= rom.lastModified()) return;
    Path part = new File(getFilesDir(), "game.part").toPath();
    try (InputStream file = new FileInputStream(rom);
         InputStream in = NdsRom.open(file, rom.getName())) {
      Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
    }
    Files.move(part, game, StandardCopyOption.REPLACE_EXISTING);
  }

  /** The menus' redrawn pictures are kept here. Another version of this app may draw them in another way. */
  private File pictures() throws Exception {
    String name = "pictures-" + getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
    File[] old = getCacheDir().listFiles((dir, other) -> other.startsWith("pictures-") && !other.equals(name));
    if (old != null) for (File file : old) file.delete();
    return new File(getCacheDir(), name);
  }

  @Override
  protected String[] environment(File files, File saves) throws Exception {
    File rom = rom(files);
    String chosen = String.valueOf(getIntent().getStringExtra(EXTRA_LANGUAGE));
    String language = chosen.equals("Deutsch") ? "de"
        : chosen.equals("English") ? "en"
                                   : getResources().getConfiguration().getLocales().get(0).getLanguage();
    int number = LANGUAGES.indexOf(language);
    makeArt(number < 0 ? 1 : number);
    return new String[] {"WILDWORLD_ROM",
        (NdsRom.isZip(rom.getName()) ? unpacked() : rom).getPath(), "WILDWORLD_SAVES", saves.getPath(),
        "WILDWORLD_LANGUAGE", String.valueOf(number < 0 ? 1 : number), "WILDWORLD_PICTURES", pictures().getPath()};
  }

  // ---- Picture ----
  /** The largest Adreno that is too slow for the whole screen, and the lines it draws instead. */
  private static final int WEAK_ADRENO = 620, WEAK_LINES = 640;

  @Override
  protected int maxLines() {
    Matcher adreno = Pattern.compile("Adreno.*?(\\d{3})").matcher(graphicsChip());
    // Android's display hardware makes it as large as the screen, which costs the graphics chip nothing.
    return adreno.find() && Integer.parseInt(adreno.group(1)) <= WEAK_ADRENO ? WEAK_LINES : super.maxLines();
  }

  /** Its name as OpenGL gives it, for which there has to be a context. */
  private static String graphicsChip() {
    EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
    int[] version = new int[2], count = new int[1];
    if (!EGL14.eglInitialize(display, version, 0, version, 1)) return "";
    EGLConfig[] configs = new EGLConfig[1];
    EGL14.eglChooseConfig(display, new int[] {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE}, 0, configs, 0, 1, count, 0);
    if (count[0] == 0) return "";
    EGLContext context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
        new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
    EGLSurface surface = EGL14.eglCreatePbufferSurface(display, configs[0],
        new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
    String name = EGL14.eglMakeCurrent(display, surface, surface, context)
        ? GLES20.glGetString(GLES20.GL_RENDERER) : null;
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
    EGL14.eglDestroySurface(display, surface);
    EGL14.eglDestroyContext(display, context);
    return name == null ? "" : name;
  }

  /** The widest picture of the game: the DS's lines, and the columns that are added at the sides. */
  private static final float WIDEST = 342 / 192f;
  /** 0 on a screen that is not wider: the game fills it by itself. */
  private float shape = -1;

  @Override
  protected float screenShape() {
    if (shape < 0) {
      Point size = new Point();
      getWindowManager().getDefaultDisplay().getRealSize(size);
      shape = Math.max(size.x, size.y) > Math.min(size.x, size.y) * (WIDEST + 0.03f) ? WIDEST : 0;
    }
    return shape;
  }

  @Override
  protected RectF picture(int w, int h) {
    RectF part = picture;
    return new RectF(part.left * w, part.top * h, part.right * w, part.bottom * h);
  }

  /** From the game's thread: where the picture is, and whether it uses a second display. */
  @SuppressWarnings("unused")
  private static void onLayout(boolean dual, float left, float top, float right, float bottom) {
    WildWorldActivity activity = current;
    activity.picture = new RectF(left, top, right, bottom);
    activity.runOnUiThread(() -> {
      if (activity.isDestroyed()) return;
      if (activity.screenShape() <= 0) {
        android.view.View screen = activity.getWindow().getDecorView();
        activity.setPicture(activity.picture(screen.getWidth(), screen.getHeight()));
      }
      activity.wantsSecond = dual;
      activity.showSecond();
    });
  }

  @Override
  protected void startGame(FrameLayout parent, File files, File saves) {
    super.startGame(parent, files, saves);
    showSecond();
  }

  // ---- Second display ----
  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    showSecond();
  }

  /** The menu is EmuGo!'s: the second display would keep the buttons if a finger was there last. */
  @Override
  protected void onPause() {
    resumed = false;
    showSecond();
    super.onPause();
  }

  /** One that is on, other than the one the game is on. */
  private Display secondDisplay() {
    Display own = getWindowManager().getDefaultDisplay();
    Display[][] all = {
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION), displays.getDisplays()};
    for (Display[] some : all)
      for (Display display : some)
        if (display.getDisplayId() != own.getDisplayId() && display.getState() == Display.STATE_ON)
          return display;
    return null;
  }

  private void showSecond() {
    Display display = secondDisplay();
    nativeSecondDisplay(display != null);
    boolean show = display != null && resumed && wantsSecond && !isFinishing();
    if (second != null && (!show || second.getDisplay().getDisplayId() != display.getDisplayId())) {
      second.dismiss();
      second = null;
    }
    if (show && second == null) second = SecondScreen.show(this, display);
  }

  // ---- src/main/cpp/screens.cpp ----
  private static native void nativeInit();
  private static native void nativeFont(ByteBuffer pixels, int width, int height, float[] shapes);
  private static native void nativeShapes(ByteBuffer pixels, int width, int height, float[] cells);
  private static native void nativeArt(int kind, ByteBuffer pixels, int width, int height, float unit);
  private static native String[] nativePictures(boolean items);
  private static native void nativePicture(boolean item, String name, ByteBuffer pixels, int width, int height);

  private static native void nativeBattery(boolean low);
  static native void nativeSecondDisplay(boolean there);
  static native void nativeSecondSurface(android.view.Surface surface, int width, int height);
  static native void nativeSecondTouch(int finger, boolean down, float x, float y);
}
