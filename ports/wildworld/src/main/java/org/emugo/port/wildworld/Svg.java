package org.emugo.port.wildworld;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.util.Xml;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/**
 * As much of SVG as the pictures in assets/ui need, which Android cannot read itself: filled paths of
 * M, L, C, Q and Z in absolute numbers, rounded rectangles and circles, and lines around them.
 */
class Svg {
  /** The ids of what the game gives its color, in this order: they become red, green and blue. */
  private static final List<String> COLORED = List.of("outline", "rim", "fill");

  private static final Pattern PART = Pattern.compile("[MLCQZ]|-?[0-9.]+");

  private static class Shape {
    Path path;
    int color;
    float line;
    String id;
  }

  private final List<Shape> shapes = new ArrayList<>();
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
        Shape shape = new Shape();
        shape.path = path(xml);
        shape.color = Color.parseColor(xml.getAttributeValue(null, "fill"));
        shape.line = number(xml, "stroke-width");
        shape.id = xml.getAttributeValue(null, "id");
        shapes.add(shape);
      }
    } catch (XmlPullParserException | IllegalArgumentException | NullPointerException e) {
      throw new IOException("Not an SVG that is understood", e);
    }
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
      int colored = COLORED.indexOf(shape.id);
      if (colored >= 0) {
        paint.setColor(0xFF000000 | 0xFF0000 >> (colored * 8));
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
