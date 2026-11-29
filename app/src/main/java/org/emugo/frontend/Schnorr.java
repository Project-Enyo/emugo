package org.emugo.frontend;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * BIP-340 Schnorr signatures on secp256k1, as Nostr relays require for every event. EmuGo! signs
 * only throwaway messages for finding the other player, with a fresh key each time; nothing here
 * guards a lasting identity, so a plain BigInteger implementation is enough.
 */
final class Schnorr {
  private static final BigInteger P = new BigInteger(
      "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16);
  private static final BigInteger N = new BigInteger(
      "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16);
  private static final BigInteger[] G = {
      new BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16),
      new BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)};

  private final BigInteger secret;
  final byte[] publicKey; // 32-byte x coordinate

  /** A fresh random key. */
  Schnorr() {
    SecureRandom random = new SecureRandom();
    BigInteger d;
    do {
      d = new BigInteger(256, random);
    } while (d.signum() == 0 || d.compareTo(N) >= 0);
    secret = d;
    publicKey = bytes(multiply(G, d)[0]);
  }

  private static BigInteger[] add(BigInteger[] a, BigInteger[] b) {
    if (a == null) return b;
    if (b == null) return a;
    BigInteger lambda;
    if (a[0].equals(b[0])) {
      if (!a[1].equals(b[1]) || a[1].signum() == 0) return null;
      lambda = a[0].pow(2).multiply(BigInteger.valueOf(3))
                   .multiply(a[1].shiftLeft(1).modInverse(P)).mod(P);
    } else {
      lambda = b[1].subtract(a[1]).multiply(b[0].subtract(a[0]).modInverse(P)).mod(P);
    }
    BigInteger x = lambda.pow(2).subtract(a[0]).subtract(b[0]).mod(P);
    BigInteger y = lambda.multiply(a[0].subtract(x)).subtract(a[1]).mod(P);
    return new BigInteger[] {x, y};
  }

  private static BigInteger[] multiply(BigInteger[] point, BigInteger k) {
    BigInteger[] result = null, addend = point;
    for (int i = 0; i < k.bitLength(); i++) {
      if (k.testBit(i)) result = add(result, addend);
      addend = add(addend, addend);
    }
    return result;
  }

  private static byte[] bytes(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] out = new byte[32];
    int copy = Math.min(32, raw.length);
    System.arraycopy(raw, raw.length - copy, out, 32 - copy, copy);
    return out;
  }

  static byte[] sha256(byte[]... parts) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (byte[] part : parts) digest.update(part);
      return digest.digest();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] tagged(String tag, byte[]... parts) {
    byte[] tagHash = sha256(tag.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    byte[][] all = new byte[parts.length + 2][];
    all[0] = tagHash;
    all[1] = tagHash;
    System.arraycopy(parts, 0, all, 2, parts.length);
    return sha256(all);
  }

  /** The 64-byte signature of a 32-byte message. */
  byte[] sign(byte[] message) {
    BigInteger[] point = multiply(G, secret);
    BigInteger d = point[1].testBit(0) ? N.subtract(secret) : secret;
    byte[] aux = new byte[32];
    new SecureRandom().nextBytes(aux);
    byte[] t = bytes(d);
    byte[] auxHash = tagged("BIP0340/aux", aux);
    for (int i = 0; i < 32; i++) t[i] ^= auxHash[i];
    BigInteger k0 = new BigInteger(1, tagged("BIP0340/nonce", t, publicKey, message)).mod(N);
    if (k0.signum() == 0) throw new IllegalStateException("nonce");
    BigInteger[] r = multiply(G, k0);
    BigInteger k = r[1].testBit(0) ? N.subtract(k0) : k0;
    byte[] rx = bytes(r[0]);
    BigInteger e = new BigInteger(1, tagged("BIP0340/challenge", rx, publicKey, message)).mod(N);
    byte[] signature = new byte[64];
    System.arraycopy(rx, 0, signature, 0, 32);
    System.arraycopy(bytes(k.add(e.multiply(d)).mod(N)), 0, signature, 32, 32);
    return signature;
  }

  static String hex(byte[] data) {
    StringBuilder out = new StringBuilder(data.length * 2);
    for (byte b : data) out.append(String.format(java.util.Locale.ROOT, "%02x", b));
    return out.toString();
  }
}
