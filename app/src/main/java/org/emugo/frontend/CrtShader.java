package org.emugo.frontend;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/**
 * The glass of a tube television, close up, drawn by the GPU (Android 13 and newer). Every line of
 * the picture is a beam that gets thicker the brighter it is, so white text swells until its lines
 * touch while dark areas fall apart into thin ones. The beams light stripes of red, green and blue
 * phosphor with a dark gap after each three; bright phosphor saturates and hides the gap. Red and
 * blue miss green by a hair, which gives white edges their coloured fringes, and bright areas
 * shine into the glass around them.
 */
@TargetApi(33)
final class CrtShader {
  // Light is the square of the colour value, close enough to a television's curve.
  private static final String CODE =
      "uniform shader picture;\n"
      + "uniform shader glow;\n"
      + "uniform float2 origin;\n"
      // Pixels of the picture, and of the glow, for each pixel of the screen.
      + "uniform float2 scale;\n"
      + "uniform float2 glowScale;\n"
      // Rows of the picture for each line of the television: 1, or 2 when interlaced.
      + "uniform float rows;\n"
      + "uniform float fringe;\n"
      // The thinnest beam, in lines, and how much of the gaps between lines shows at all.
      + "uniform float thin;\n"
      + "uniform float gaps;\n"
      // Width of three stripes and their gap in screen pixels, and where each colour sits in it.
      + "uniform float pitch;\n"
      + "uniform float3 stripes;\n"
      + "float3 row(float x, float y) {\n"
      + "  return float3(picture.eval(float2(x - fringe, y)).r, picture.eval(float2(x, y)).g,\n"
      + "      picture.eval(float2(x + fringe, y)).b);\n"
      + "}\n"
      + "float3 beam(float3 color, float distance, float flatShare) {\n"
      + "  float3 width = mix(float3(thin), float3(max(thin, .39)), color);\n"
      + "  float3 shape = exp(-distance * distance / (2. * width * width));\n"
      + "  return color * color * mix(float3(flatShare), shape, gaps);\n"
      + "}\n"
      + "half4 main(float2 position) {\n"
      + "  float2 at = position - origin;\n"
      + "  float x = at.x * scale.x - .5;\n"
      + "  float part = fract(x);\n"
      // Between soft and blocky, so pixels stay readable but have no hard edges.
      + "  x = floor(x) + .5 + mix(part, part * part * (3. - 2. * part), .7);\n"
      + "  float line = at.y * scale.y / rows - .5;\n"
      + "  float below = fract(line);\n"
      + "  float y = (floor(line) + .5) * rows, next = y + rows;\n"
      // Interlaced pictures keep the detail of all their rows.
      + "  if (rows > 1.) y = next = at.y * scale.y;\n"
      + "  float3 upper = row(x, y);\n"
      + "  float3 lower = rows > 1. ? upper : row(x, next);\n"
      + "  float3 light = beam(upper, below, 1. - below) + beam(lower, 1. - below, below);\n"
      + "  float3 phase = (floor(at.x) + .5) / pitch - stripes;\n"
      + "  float3 mask = .5 + .5 * cos(6.2831853 * phase);\n"
      // The mean of the squared wave is .375: dividing by it keeps the brightness.
      + "  mask = mask * mask / .375;\n"
      + "  float peak = max(light.r, max(light.g, light.b));\n"
      + "  light *= mix(float3(1.), mask, mix(.85, .55, clamp(peak, 0., 1.)));\n"
      + "  float3 halo = glow.eval(at * glowScale).rgb;\n"
      + "  light = light * 1.6 + halo * halo * float3(.09, .095, .13);\n"
      + "  float gray = dot(light, float3(.3, .59, .11));\n"
      + "  light = max(mix(float3(gray), light, 1.12), 0.);\n"
      // Rolls off instead of clipping, so bright colours keep their hue.
      + "  light = light / pow(1. + light * light * light * light, float3(.25));\n"
      + "  return half4(half3(sqrt(light)), 1.);\n"
      + "}\n";

  private final RuntimeShader shader = new RuntimeShader(CODE);
  private final Paint paint = new Paint();
  /** How far red and blue miss green, as a part of the line's length. */
  private final float fringe;

  CrtShader(boolean wired) {
    fringe = wired ? .0005f : .001f;
    paint.setShader(shader);
  }

  void draw(Canvas canvas, Bitmap frame, Bitmap glow, int lines, Rect target) {
    float width = target.width(), height = target.height(), size = height / lines;
    shader.setFloatUniform("origin", target.left, target.top);
    shader.setFloatUniform("scale", frame.getWidth() / width, frame.getHeight() / height);
    shader.setFloatUniform("glowScale", glow.getWidth() / width, glow.getHeight() / height);
    shader.setFloatUniform("rows", frame.getHeight() / (float) lines);
    shader.setFloatUniform("fringe", frame.getWidth() * fringe);
    // A beam thinner than the screen can show would flicker and show bands.
    shader.setFloatUniform("thin", Math.max(.25f, .7f / size));
    shader.setFloatUniform("gaps", Math.max(0, Math.min(1, size - 2)));
    // About as many stripes as a living-room television had, in whole pixels against moire.
    int pitch = Math.max(3, Math.round(width / 360));
    shader.setFloatUniform("pitch", pitch);
    if (pitch == 3) shader.setFloatUniform("stripes", 1 / 6f, .5f, 5 / 6f);
    else shader.setFloatUniform("stripes", .125f, .375f, .625f);
    // New ones each time: a shader keeps showing the pixels its bitmap had when it was made.
    shader.setInputShader("picture", input(frame));
    shader.setInputShader("glow", input(glow));
    canvas.drawRect(target, paint);
  }

  private static BitmapShader input(Bitmap bitmap) {
    BitmapShader input = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    input.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
    return input;
  }
}
