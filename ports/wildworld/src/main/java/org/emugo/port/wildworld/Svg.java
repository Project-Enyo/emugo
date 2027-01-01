package org.emugo.port.wildworld;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.Xml;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/**
 * As much of SVG as the pictures in assets/ui need, which Android cannot read itself: filled paths of
 * M, L, C, Q and Z in absolute numbers, rounded rectangles and circles, lines around them, and gradients
 * in the picture's own units that come before what is filled with them.
 */
class Svg {
  /** The ids of what the game gives its color, in this order: they become red, green and blue. */
  private static final List<String> COLORED = List.of("outline", "rim", "fill");

  private static final Pattern PART = Pattern.compile("[MLCQZ]|-?[0-9.]+");

  private static class Shape {
    Path path;
    int color;
    Shader shader;
    float line;
    float opacity;
    String id;
  }

  private final List<Shape> shapes = new ArrayList<>();
  private final Map<String, Shader> gradients = new HashMap<>();
  float left;
  float top;
  float width;
  float height;

  Svg(InputStream in) throws IOException {
    try {
      XmlPullParser xml = Xml.newPullParser();
      xml.setInput(in, "UTF-8");
      while (xml.next() != XmlPullParser.END_DOCUMENT) {
        if (xml.getEventType() != XmlPullParser.START_TAG) continue;
        if (xml.getName().equals("svg")) {
          String[] box = xml.getAttributeValue(null, "viewBox").split(" ");
          left = Float.parseFloat(box[0]);
          top = Float.parseFloat(box[1]);
          width = Float.parseFloat(box[2]);
          height = Float.parseFloat(box[3]);
          continue;
        }
        if (xml.getName().endsWith("Gradient")) {
          String name = xml.getAttributeValue(null, "id");
          gradients.put("url(#" + name + ")", gradient(xml));
          continue;
        }
        Shape shape = new Shape();
        shape.path = path(xml);
        String fill = xml.getAttributeValue(null, "fill");
        shape.shader = gradients.get(fill);
        shape.color = shape.shader == null ? Color.parseColor(fill) : Color.BLACK;
        shape.line = number(xml, "stroke-width");
        shape.opacity = xml.getAttributeValue(null, "fill-opacity") == null ? 1 : number(xml, "fill-opacity");
        shape.id = xml.getAttributeValue(null, "id");
        shapes.add(shape);
      }
    } catch (XmlPullParserException | IllegalArgumentException | NullPointerException e) {
      throw new IOException("Not an SVG that is understood", e);
    }
  }

  /** Goes on to its end. */
  private static Shader gradient(XmlPullParser xml) throws XmlPullParserException, IOException {
    String kind = xml.getName();
    float[] at = kind.equals("linearGradient")
        ? new float[] {number(xml, "x1"), number(xml, "y1"), number(xml, "x2"), number(xml, "y2")}
        : new float[] {number(xml, "cx"), number(xml, "cy"), number(xml, "r")};
    List<Integer> colors = new ArrayList<>();
    List<Float> places = new ArrayList<>();
    while (xml.next() != XmlPullParser.END_TAG || !xml.getName().equals(kind)) {
      if (xml.getEventType() != XmlPullParser.START_TAG) continue;
      places.add(number(xml, "offset"));
      colors.add(Color.parseColor(xml.getAttributeValue(null, "stop-color")));
    }
    int[] color = new int[colors.size()];
    float[] place = new float[color.length];
    for (int i = 0; i < color.length; i++) {
      color[i] = colors.get(i);
      place[i] = places.get(i);
    }
    return at.length == 4
        ? new LinearGradient(at[0], at[1], at[2], at[3], color, place, Shader.TileMode.CLAMP)
        : new RadialGradient(at[0], at[1], at[2], color, place, Shader.TileMode.CLAMP);
  }

  private static float number(XmlPullParser xml, String name) {
    String value = xml.getAttributeValue(null, name);
    return value == null ? 0 : Float.parseFloat(value);
  }

  private static Path path(XmlPullParser xml) {
    Path out = new Path();
    switch (xml.getName()) {
      case "rect" -> {
        float x = number(xml, "x");
        float y = number(xml, "y");
        float round = number(xml, "rx");
        out.addRoundRect(new RectF(x, y, x + number(xml, "width"), y + number(xml, "height")), round, round, Path.Direction.CW);
      }
      case "circle" -> out.addCircle(number(xml, "cx"), number(xml, "cy"), number(xml, "r"), Path.Direction.CW);
      case "path" -> read(xml.getAttributeValue(null, "d"), out);
      default -> throw new IllegalArgumentException(xml.getName());
    }
    return out;
  }

  private static void read(String data, Path out) {
    Matcher parts = PART.matcher(data);
    char kind = 0;
    float[] at = new float[6];
    int count = 0;
    while (parts.find()) {
      String part = parts.group();
      if (Character.isLetter(part.charAt(0))) {
        kind = part.charAt(0);
        count = 0;
        if (kind == 'Z') out.close();
        continue;
      }
      at[count++] = Float.parseFloat(part);
      if (count < (kind == 'C' ? 6 : kind == 'Q' ? 4 : 2)) continue;
      count = 0;
      switch (kind) {
        case 'M' -> out.moveTo(at[0], at[1]);
        case 'L' -> out.lineTo(at[0], at[1]);
        case 'Q' -> out.quadTo(at[0], at[1], at[2], at[3]);
        case 'C' -> out.cubicTo(at[0], at[1], at[2], at[3], at[4], at[5]);
        default -> throw new IllegalArgumentException(data);
      }
    }
  }

  /** So large that a unit is as many pixels as scale says. */
  void draw(Canvas canvas, float x, float y, float scale) {
    canvas.save();
    canvas.translate(x, y);
    canvas.scale(scale, scale);
    canvas.clipRect(0, 0, width, height);
    canvas.translate(-left, -top);
    for (Shape shape : shapes) {
      Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
      paint.setColor(shape.color);
      paint.setShader(shape.shader);
      int colored = COLORED.indexOf(shape.id);
      if (colored >= 0) {
        paint.setColor(0xFF000000 | 0xFF0000 >> (colored * 8));
        paint.setAlpha(Math.round(shape.opacity * 255));
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
      }
      if (shape.line > 0) {
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setStrokeWidth(shape.line);
      }
      canvas.drawPath(shape.path, paint);
    }
    canvas.restore();
  }
}
