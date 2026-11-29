package org.emugo.frontend;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Quiet interface sounds. Most are synthesized in code (soft sine blips with short decays); the
 * screenshot shutter and the delete sound are recordings made for EmuGo! (res/raw).
 *
 * <p>They play through one low-latency AudioTrack at the device's native rate, mixed here. The
 * track keeps running while the player uses the interface and stops after a while without input:
 * Android puts an idle output into standby, and waking it delays a sound noticeably behind the
 * selection it belongs to. Settings > System > Sounds turns them off.
 */
final class Sounds {
  enum Sound {
    MOVE, SELECT, BACK, OPEN, CLOSE, TOGGLE_ON, TOGGLE_OFF, LAUNCH,
    /** A screenshot was taken. */
    SHUTTER,
    /** The rewind timeline opened. */
    REWIND,
    /** Something was deleted, such as a screenshot. */
    DELETE,
    // Network play.
    /** A button pressed while entering a code. */
    CODE_KEY,
    /** The code was wrong, expired or the join was refused. */
    CODE_ERROR,
    /** The connection to the other player is up. */
    CONNECTED,
    /** The other player joined the game. */
    PLAYER_JOINED,
    /** The other player left. */
    PLAYER_LEFT,
    /** The connection dropped. */
    DISCONNECTED
  }

  private static final int RATE = 48000;
  /** The track stops after this long without a sound or a key press. */
  private static final long IDLE_MS = 30000;
  private static final float[][] samples = new float[Sound.values().length][];
  private static final Object lock = new Object();
  private static final List<float[]> voices = new ArrayList<>(); // sample data
  private static final List<int[]> positions = new ArrayList<>(); // read position per voice
  private static Library library;
  private static Context app;
  private static Thread mixer;
  private static volatile long lastActivity;
  private static long lastMove;
  private static boolean prepared;

  private Sounds() {}

  /** Renders and decodes the sounds once, in the background. */
  static synchronized void init(Context context) {
    if (prepared) return;
    prepared = true;
    app = context.getApplicationContext();
    library = new Library(app);
    new Thread(() -> {
      for (Sound sound : Sound.values()) {
        int recorded = recording(sound);
        float[] data = recorded != 0 ? decode(app, recorded) : render(sound);
        synchronized (lock) {
          samples[sound.ordinal()] = data;
        }
      }
    }, "EmuGo-sounds").start();
  }

  /** Counts plays, so a caller can tell whether an action played a sound of its own. */
  static int played;

  /** Sounds recorded for EmuGo! rather than synthesized: a raw resource, or 0. */
  private static int recording(Sound sound) {
    switch (sound) {
      case SHUTTER:
        return R.raw.camera_shutter;
      case DELETE:
        return R.raw.trash_empty;
      default:
        return 0;
    }
  }

  /**
   * Input is coming: wakes the output ahead of the sound it will likely ask for. Called on every
   * key press in the interface.
   */
  static void wake() {
    if (library == null || !library.get("sounds", true)) return;
    lastActivity = SystemClock.uptimeMillis();
    synchronized (lock) {
      if (mixer == null) {
        mixer = new Thread(Sounds::mix, "EmuGo-mixer");
        mixer.setPriority(Thread.MAX_PRIORITY);
        mixer.start();
      }
    }
  }

  /** The interface went to the background: no more sounds until the next key press. */
  static void sleep() {
    // A moment more, so a sound that just started (a game launching) still finishes.
    lastActivity = Math.min(lastActivity, SystemClock.uptimeMillis() - IDLE_MS + 1500);
  }

  static void play(Sound sound) {
    played++;
    if (library == null || !library.get("sounds", true)) return;
    if (sound == Sound.MOVE) {
      // Held D-pads repeat fast; a tick per row would turn into a buzz.
      long now = SystemClock.uptimeMillis();
      if (now - lastMove < 45) return;
      lastMove = now;
    }
    wake();
    synchronized (lock) {
      float[] data = samples[sound.ordinal()];
      if (data == null) return;
      if (voices.size() >= 4) {
        voices.remove(0);
        positions.remove(0);
      }
      voices.add(data);
      positions.add(new int[1]);
    }
  }

  private static void mix() {
    AudioManager audio = app.getSystemService(AudioManager.class);
    int burst = 240;
    try {
      String value = audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
      if (value != null) burst = Math.max(64, Math.min(1024, Integer.parseInt(value)));
    } catch (Exception ignored) {
    }
    AudioTrack track = null;
    try {
      track = new AudioTrack.Builder()
                  .setAudioAttributes(new AudioAttributes.Builder()
                          // The media stream, so the volume keys control it; system and touch
                          // sounds are muted on many handhelds.
                          .setUsage(AudioAttributes.USAGE_GAME)
                          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                          .build())
                  .setAudioFormat(new AudioFormat.Builder()
                          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                          .setSampleRate(RATE)
                          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                          .build())
                  .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                  .setTransferMode(AudioTrack.MODE_STREAM)
                  .setBufferSizeInBytes(burst * 2 * 2)
                  .build();
      track.play();
      short[] out = new short[burst];
      float[] sum = new float[burst];
      while (SystemClock.uptimeMillis() - lastActivity < IDLE_MS) {
        java.util.Arrays.fill(sum, 0);
        synchronized (lock) {
          for (int v = voices.size() - 1; v >= 0; v--) {
            float[] data = voices.get(v);
            int[] position = positions.get(v);
            int n = Math.min(burst, data.length - position[0]);
            for (int i = 0; i < n; i++) sum[i] += data[position[0] + i];
            position[0] += n;
            if (position[0] >= data.length) {
              voices.remove(v);
              positions.remove(v);
            }
          }
        }
        for (int i = 0; i < burst; i++)
          out[i] = (short) Math.round(Math.max(-1f, Math.min(1f, sum[i])) * 32767);
        // Blocks until the hardware takes the buffer, which paces this loop.
        if (track.write(out, 0, burst) < 0) break;
      }
    } catch (Exception ignored) {
    } finally {
      if (track != null) {
        try {
          track.stop();
        } catch (IllegalStateException ignored) {
        }
        track.release();
      }
      synchronized (lock) {
        mixer = null;
        voices.clear();
        positions.clear();
      }
    }
  }

  /** A recording as mono samples at RATE. */
  private static float[] decode(Context context, int resource) {
    MediaExtractor extractor = new MediaExtractor();
    MediaCodec codec = null;
    try (android.content.res.AssetFileDescriptor file =
             context.getResources().openRawResourceFd(resource)) {
      extractor.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
      extractor.selectTrack(0);
      MediaFormat format = extractor.getTrackFormat(0);
      codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
      codec.configure(format, null, null, 0);
      codec.start();
      int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
      int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      boolean inputDone = false;
      while (true) {
        if (!inputDone) {
          int in = codec.dequeueInputBuffer(10000);
          if (in >= 0) {
            int size = extractor.readSampleData(codec.getInputBuffer(in), 0);
            if (size < 0) {
              codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
              inputDone = true;
            } else {
              codec.queueInputBuffer(in, 0, size, extractor.getSampleTime(), 0);
              extractor.advance();
            }
          }
        }
        int out = codec.dequeueOutputBuffer(info, 10000);
        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat changed = codec.getOutputFormat();
          rate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE);
          channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        } else if (out >= 0) {
          ByteBuffer buffer = codec.getOutputBuffer(out);
          byte[] chunk = new byte[info.size];
          buffer.position(info.offset);
          buffer.get(chunk);
          pcm.write(chunk, 0, chunk.length);
          codec.releaseOutputBuffer(out, false);
          if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
        }
      }
      ByteBuffer bytes = ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
      int frames = bytes.remaining() / 2 / channels;
      float[] mono = new float[frames];
      for (int f = 0; f < frames; f++) {
        float total = 0;
        for (int c = 0; c < channels; c++) total += bytes.getShort() / 32768f;
        mono[f] = total / channels;
      }
      if (rate == RATE) return mono;
      // Linear resampling to the output rate.
      int length = (int) ((long) frames * RATE / rate);
      float[] resampled = new float[length];
      for (int i = 0; i < length; i++) {
        double position = (double) i * rate / RATE;
        int index = (int) position;
        float fraction = (float) (position - index);
        float a = mono[Math.min(index, frames - 1)], b = mono[Math.min(index + 1, frames - 1)];
        resampled[i] = a + (b - a) * fraction;
      }
      return resampled;
    } catch (Exception e) {
      return null;
    } finally {
      if (codec != null) {
        try {
          codec.stop();
        } catch (Exception ignored) {
        }
        codec.release();
      }
      extractor.release();
    }
  }

  // A tone: frequency glides from f0 to f1, volume decays exponentially after a 2 ms attack.
  private static void tone(float[] out, int start, float seconds, float f0, float f1, float gain,
      float decay) {
    int n = Math.min(out.length - start, Math.round(seconds * RATE));
    double phase = 0;
    for (int i = 0; i < n; i++) {
      float t = i / (float) RATE;
      float progress = i / (float) n;
      double f = f0 + (f1 - f0) * progress;
      phase += 2 * Math.PI * f / RATE;
      float attack = Math.min(1f, t / 0.002f);
      float release = Math.min(1f, (n - i) / (RATE * 0.004f)); // no click at the end
      float envelope = attack * release * (float) Math.exp(-t * decay);
      // A little second harmonic keeps it round rather than beepy.
      out[start + i] +=
          gain * envelope * (float) (Math.sin(phase) * 0.85 + Math.sin(phase * 2) * 0.15);
    }
  }

  // Noise through a one-pole low-pass: brightness 0 (dull) to 1 (bright), decaying like tone().
  private static void noise(float[] out, int start, float seconds, float gain, float decay,
      float brightness, long seed) {
    int n = Math.min(out.length - start, Math.round(seconds * RATE));
    java.util.Random random = new java.util.Random(seed);
    float low = 0;
    for (int i = 0; i < n; i++) {
      float t = i / (float) RATE;
      low += brightness * ((random.nextFloat() * 2 - 1) - low);
      float attack = Math.min(1f, t / 0.001f);
      float release = Math.min(1f, (n - i) / (RATE * 0.003f));
      out[start + i] += gain * attack * release * (float) Math.exp(-t * decay) * low;
    }
  }

  private static float[] render(Sound sound) {
    float[] out;
    switch (sound) {
      case MOVE:
        out = new float[seconds(0.03f)];
        tone(out, 0, 0.03f, 1900, 1900, 0.16f, 160);
        break;
      case SELECT:
        out = new float[seconds(0.11f)];
        tone(out, 0, 0.05f, 880, 880, 0.30f, 50);
        tone(out, seconds(0.045f), 0.065f, 1320, 1320, 0.30f, 45);
        break;
      case BACK:
        out = new float[seconds(0.1f)];
        tone(out, 0, 0.045f, 1180, 1180, 0.26f, 55);
        tone(out, seconds(0.04f), 0.06f, 790, 790, 0.26f, 50);
        break;
      case OPEN:
        out = new float[seconds(0.12f)];
        tone(out, 0, 0.12f, 520, 980, 0.24f, 22);
        break;
      case CLOSE:
        out = new float[seconds(0.12f)];
        tone(out, 0, 0.12f, 980, 520, 0.24f, 22);
        break;
      case TOGGLE_ON:
        out = new float[seconds(0.16f)];
        tone(out, 0, 0.08f, 1046.5f, 1046.5f, 0.26f, 35);
        tone(out, seconds(0.06f), 0.1f, 1568f, 1568f, 0.26f, 30);
        break;
      case TOGGLE_OFF:
        out = new float[seconds(0.16f)];
        tone(out, 0, 0.08f, 1568f, 1568f, 0.24f, 35);
        tone(out, seconds(0.06f), 0.1f, 1046.5f, 1046.5f, 0.24f, 30);
        break;
      case REWIND:
        // A tape spinning backwards: a quick falling warble.
        out = new float[seconds(0.28f)];
        for (int i = 0; i < 4; i++)
          tone(out, seconds(0.06f * i), 0.07f, 1500 - 220 * i, 1150 - 220 * i, 0.2f, 25);
        break;
      case CODE_KEY:
        out = new float[seconds(0.05f)];
        tone(out, 0, 0.05f, 1320, 1320, 0.2f, 70);
        noise(out, 0, 0.012f, 0.12f, 300, 0.9f, 3);
        break;
      case CODE_ERROR:
        // Two low, slightly flat buzzes.
        out = new float[seconds(0.3f)];
        tone(out, 0, 0.11f, 233f, 220f, 0.3f, 12);
        tone(out, seconds(0.15f), 0.13f, 220f, 207f, 0.3f, 12);
        break;
      case CONNECTED:
        // A fifth, then the octave: settled and bright.
        out = new float[seconds(0.3f)];
        tone(out, 0, 0.12f, 783.99f, 783.99f, 0.22f, 22);
        tone(out, seconds(0.09f), 0.2f, 1174.66f, 1174.66f, 0.22f, 16);
        tone(out, seconds(0.09f), 0.2f, 1567.98f, 1567.98f, 0.12f, 16);
        break;
      case PLAYER_JOINED:
        out = new float[seconds(0.3f)];
        tone(out, 0, 0.1f, 659.25f, 659.25f, 0.24f, 25);
        tone(out, seconds(0.08f), 0.1f, 880f, 880f, 0.24f, 25);
        tone(out, seconds(0.16f), 0.14f, 1318.5f, 1318.5f, 0.24f, 18);
        break;
      case PLAYER_LEFT:
        out = new float[seconds(0.3f)];
        tone(out, 0, 0.1f, 1318.5f, 1318.5f, 0.22f, 25);
        tone(out, seconds(0.08f), 0.1f, 880f, 880f, 0.22f, 25);
        tone(out, seconds(0.16f), 0.14f, 659.25f, 659.25f, 0.22f, 18);
        break;
      case DISCONNECTED:
        // A falling glide that fades out, like a line going dead.
        out = new float[seconds(0.4f)];
        tone(out, 0, 0.4f, 880, 330, 0.24f, 7);
        break;
      case LAUNCH:
      default:
        // C, E, G and the octave: a short rising arpeggio.
        out = new float[seconds(0.34f)];
        float[] notes = {523.25f, 659.25f, 783.99f, 1046.5f};
        for (int i = 0; i < notes.length; i++)
          tone(out, seconds(0.055f * i), 0.17f, notes[i], notes[i], 0.22f, 18);
        break;
    }
    return out;
  }

  private static int seconds(float value) {
    return Math.round(value * RATE);
  }


}
