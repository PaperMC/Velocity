/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.proxy.CrumpleTestSupport;
import com.velocitypowered.proxy.crypto.SessionKeyExchange.SessionKeys;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.papermc.crumple.Crumple;
import io.papermc.crumple.CrumpleBuffers;
import io.papermc.crumple.encryption.CrumpleCipher;
import io.papermc.crumple.encryption.CrumpleCipherFactory;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionKeyExchangeTest {

  private static final HexFormat HEX = HexFormat.of();
  private static final String SERVER = "server";
  private static final String CLIENT = "Notch";
  private static final int PROTOCOL = 349;
  private static final long SALT = 0x0123456789ABCDEFL;

  private final SecureRandom random = new SecureRandom();
  private KeyPair serverPair;
  private KeyPair clientPair;

  @BeforeAll
  static void setUpCrumple() {
    CrumpleTestSupport.load();
  }

  @BeforeEach
  void setUp() {
    serverPair = SessionKeyExchange.generateKeyPair(random);
    clientPair = SessionKeyExchange.generateKeyPair(random);
  }

  @Test
  void base32HexMatchesRfc4648() {
    // RFC 4648, section 10 - only whole 5-byte groups, as we never pad
    assertEquals("", SessionKeyExchange.base32Hex(new byte[0]));
    assertEquals("CPNMUOJ1", SessionKeyExchange.base32Hex(ascii("fooba")));
    assertEquals("0000000000000000", SessionKeyExchange.base32Hex(new byte[10]));
    byte[] ones = new byte[5];
    Arrays.fill(ones, (byte) 0xFF);
    assertEquals("VVVVVVVV", SessionKeyExchange.base32Hex(ones));
  }

  @Test
  void parsePublicKeyRoundTrips() throws GeneralSecurityException {
    byte[] encoded = clientPair.getPublic().getEncoded();
    assertArrayEquals(encoded, SessionKeyExchange.parsePublicKey(encoded).getEncoded());
  }

  @Test
  void parsePublicKeyRejectsOtherCurves() throws GeneralSecurityException {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("XDH");
    generator.initialize(NamedParameterSpec.X448, random);
    byte[] x448 = generator.generateKeyPair().getPublic().getEncoded();
    assertThrows(GeneralSecurityException.class, () -> SessionKeyExchange.parsePublicKey(x448));
  }

  @Test
  void parsePublicKeyRejectsGarbage() {
    assertThrows(GeneralSecurityException.class,
        () -> SessionKeyExchange.parsePublicKey(new byte[] {1, 2, 3}));
  }

  @Test
  void derivedKeysHaveTheRightShape() throws GeneralSecurityException {
    SessionKeys keys = derive(serverPair, clientPair, SALT);

    assertEquals("AES", keys.serverToClient().getAlgorithm());
    assertEquals("AES", keys.clientToServer().getAlgorithm());
    assertEquals(16, keys.serverToClient().getEncoded().length);
    assertEquals(16, keys.clientToServer().getEncoded().length);
    assertEquals(CrumpleCipherFactory.IV_LENGTH, keys.serverToClientIv().length);
    assertEquals(CrumpleCipherFactory.IV_LENGTH, keys.clientToServerIv().length);
    assertEquals(32, keys.integrityDigest().length);
    // 25 bytes of HMAC in base32hex
    assertEquals(40, keys.serverId().length());
    assertTrue(keys.serverId().matches("[0-9A-V]+"), keys.serverId());

    // each direction gets its own key and IV
    assertFalse(Arrays.equals(keys.serverToClient().getEncoded(),
        keys.clientToServer().getEncoded()));
    assertFalse(Arrays.equals(keys.serverToClientIv(), keys.clientToServerIv()));
  }

  @Test
  void derivationIsDeterministic() throws GeneralSecurityException {
    assertSameKeys(derive(serverPair, clientPair, SALT), derive(serverPair, clientPair, SALT));
  }

  // Known answers from vanilla 26.4-pre-2's own net.minecraft.util.crypto classes: both sides
  // ran SessionKeyExchange.createSessionKeys, the client's computeIntegrityDigest is its
  // signature, computeKeysAuthenticationDigest the server id, IVs from IVGenerator(signature),
  // and the ciphertexts are each side's StreamCryptoUtils AES/CFB8 output for VANILLA_PLAINTEXT.
  private static final byte[] VANILLA_PLAINTEXT =
      "Velocity 26.4 known answer".getBytes(StandardCharsets.UTF_8);

  private static final VanillaVector VANILLA_AUTHENTICATED = new VanillaVector(
      "server", "Notch", 1073742174, 81985529216486895L, true,
      "302e020100300506032b656e042204205478c5613ba5000d00189e7f8daaf69f92294f8cd2cbf552f618108e"
          + "dc7958db",
      "302a300506032b656e0321009ae55a19e16e7cca1090d28a0a0bfdf3f6520baa21396b47f6c5d674a5223700",
      "302a300506032b656e0321000c3663bd4d628c6631ddced483ebb76e191ef4fde62c542d8b2c188f2879296b",
      "3eefb2ea1d95bb3bd207aa58f9a88b945f48be3e53e495c48c8efac18d9d6360",
      "0TE8IQADBPBPAVDLKLA1GAB3RV2I4SMO70PVR0KT",
      "3c66b44c0119a5559cc5b953c65f4a3e",
      "2c2b3e679fc77fe1b5a8e5d2664357be",
      "5a1715088275f81730b426785b2fdfd3",
      "ac4217eb7a356e779a4f3003b45f6c56",
      "81fb4e4676a3b50bfbb87fd71a057e43e332065b238d2b3db420",
      "56c76158ed4885db198b9fc2700773d6ebe4367bf88337e22ece");

  private static final VanillaVector VANILLA_UNAUTHENTICATED = new VanillaVector(
      "server", "jeb_", 778, -6066532066870390270L, false,
      "302e020100300506032b656e0422042086a5435e64e5147b0b69c2196f8487bf38c712565899d24b422805e7"
          + "a265a617",
      "302a300506032b656e032100613def833aa695f6230f4af2aff7b04a2808d9dbfe72f7abd5a62e1bbc9cae1e",
      "302a300506032b656e032100c7e04f4d9e5fc4a8be68ef5cc5fd3284d2b2979fd65eee51c662750daff4912a",
      "4687badc15ec05eba3e9d58bf374f9f58a81d2b33104ccf96c64eb0fe7693c95",
      "7CVI49CH73VC35CK9GSSPT1SKODQMFNMIPUDHB2R",
      "bfc18072ffc000dfc11d396e152eb3ff",
      "cb01a8fcd46a15435ecab7f39b4dcee5",
      "d9c89dcf53074fdc8ca632eeb89e73f1",
      "33795b90bd6bc2b1798aa680a0d814a8",
      "2910000c58f24830980113b3d63bee8cdfde90fd0ecfb30dfc6d",
      "fe87bd0aa8e81ab37a6e79d10d98de94604db18c6321e6d03fc6");

  @Test
  void matchesVanillaAuthenticated() throws GeneralSecurityException {
    assertMatchesVanilla(VANILLA_AUTHENTICATED);
  }

  @Test
  void matchesVanillaUnauthenticated() throws GeneralSecurityException {
    assertMatchesVanilla(VANILLA_UNAUTHENTICATED);
  }

  private static void assertMatchesVanilla(VanillaVector v) throws GeneralSecurityException {
    KeyPair serverPair = new KeyPair(
        SessionKeyExchange.parsePublicKey(HEX.parseHex(v.serverPublic())),
        KeyFactory.getInstance("XDH")
            .generatePrivate(new PKCS8EncodedKeySpec(HEX.parseHex(v.serverPrivate()))));
    SessionKeys keys = SessionKeyExchange.deriveServerSide(serverPair, v.serverName(),
        SessionKeyExchange.parsePublicKey(HEX.parseHex(v.clientPublic())), v.clientName(),
        v.protocol(), v.salt(), v.authenticate());

    assertEquals(v.signature(), HEX.formatHex(keys.integrityDigest()), "integrity digest");
    assertEquals(v.serverId(), keys.serverId(), "server id");
    assertEquals(v.serverToClient(), HEX.formatHex(keys.serverToClient().getEncoded()));
    assertEquals(v.clientToServer(), HEX.formatHex(keys.clientToServer().getEncoded()));
    assertEquals(v.serverToClientIv(), HEX.formatHex(keys.serverToClientIv()));
    assertEquals(v.clientToServerIv(), HEX.formatHex(keys.clientToServerIv()));

    // vanilla's bytes, through plain JCE AES/CFB8 (vanilla's own cipher) and the cipher crumple
    // loaded on this host (native if available)
    assertEquals(v.serverToClientCiphertext(), HEX.formatHex(jce(Cipher.ENCRYPT_MODE,
        keys.serverToClient(), keys.serverToClientIv(), VANILLA_PLAINTEXT)), "encrypt with JCE");
    assertArrayEquals(VANILLA_PLAINTEXT, jce(Cipher.DECRYPT_MODE, keys.clientToServer(),
        keys.clientToServerIv(), HEX.parseHex(v.clientToServerCiphertext())), "decrypt with JCE");
    CrumpleCipherFactory factory = Crumple.cipher().factory();
    assertEquals(v.serverToClientCiphertext(), HEX.formatHex(process(
        factory.forEncryption(keys.serverToClient(), keys.serverToClientIv()),
        VANILLA_PLAINTEXT)), "encrypt with " + Crumple.cipher().name());
    assertArrayEquals(VANILLA_PLAINTEXT, process(
        factory.forDecryption(keys.clientToServer(), keys.clientToServerIv()),
        HEX.parseHex(v.clientToServerCiphertext())), "decrypt with " + Crumple.cipher().name());
  }

  private record VanillaVector(String serverName, String clientName, int protocol, long salt,
                               boolean authenticate, String serverPrivate, String serverPublic,
                               String clientPublic, String signature, String serverId,
                               String serverToClient, String clientToServer,
                               String serverToClientIv, String clientToServerIv,
                               String serverToClientCiphertext,
                               String clientToServerCiphertext) {
  }

  @Test
  void everyInputChangesTheResult() throws GeneralSecurityException {
    SessionKeys base = derive(serverPair, clientPair, SALT);

    assertAllDifferent(base, derive(serverPair, clientPair, SALT + 1));
    assertAllDifferent(base, derive(serverPair, SessionKeyExchange.generateKeyPair(random), SALT));
    assertAllDifferent(base, SessionKeyExchange.deriveServerSide(serverPair, SERVER,
        clientPair.getPublic(), "jeb_", PROTOCOL, SALT, true));
    assertAllDifferent(base, SessionKeyExchange.deriveServerSide(serverPair, "proxy",
        clientPair.getPublic(), CLIENT, PROTOCOL, SALT, true));

    // the protocol version only goes into the stream keys and the integrity digest
    SessionKeys otherProtocol = SessionKeyExchange.deriveServerSide(serverPair, SERVER,
        clientPair.getPublic(), CLIENT, PROTOCOL + 1, SALT, true);
    assertFalse(Arrays.equals(base.serverToClient().getEncoded(),
        otherProtocol.serverToClient().getEncoded()));
    assertFalse(Arrays.equals(base.integrityDigest(), otherProtocol.integrityDigest()));
    assertEquals(base.serverId(), otherProtocol.serverId());

    // the authenticate flag only goes into the integrity digest (and so the IVs)
    SessionKeys noAuth = SessionKeyExchange.deriveServerSide(serverPair, SERVER,
        clientPair.getPublic(), CLIENT, PROTOCOL, SALT, false);
    assertFalse(Arrays.equals(base.integrityDigest(), noAuth.integrityDigest()));
    assertArrayEquals(base.serverToClient().getEncoded(), noAuth.serverToClient().getEncoded());
    assertEquals(base.serverId(), noAuth.serverId());
  }

  @Test
  void sessionKeysWorkWithLoadedCipher() throws GeneralSecurityException {
    // the cipher crumple loaded on this host (native if available) as the proxy, against plain JCE
    // AES/CFB8 standing in for the client
    CrumpleCipherFactory proxy = Crumple.cipher().factory();
    SessionKeys keys = derive(serverPair, clientPair, SALT);
    byte[] data = new byte[4096];
    new Random(42).nextBytes(data);

    // server -> client
    byte[] outbound = process(proxy.forEncryption(keys.serverToClient(), keys.serverToClientIv()),
        data);
    assertFalse(Arrays.equals(data, outbound));
    assertArrayEquals(data,
        jce(Cipher.DECRYPT_MODE, keys.serverToClient(), keys.serverToClientIv(), outbound));

    // client -> server
    byte[] inbound = jce(Cipher.ENCRYPT_MODE, keys.clientToServer(), keys.clientToServerIv(), data);
    assertArrayEquals(data, process(
        proxy.forDecryption(keys.clientToServer(), keys.clientToServerIv()), inbound));

    // the two directions must not produce the same stream
    assertFalse(Arrays.equals(outbound, inbound));
  }

  private static byte[] jce(int mode, SecretKey key, byte[] iv, byte[] data)
      throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
    cipher.init(mode, key, new IvParameterSpec(iv));
    return cipher.doFinal(data);
  }

  private static byte[] process(CrumpleCipher cipher, byte[] data) {
    ByteBuf buf = CrumpleBuffers.preferredBuffer(UnpooledByteBufAllocator.DEFAULT, cipher,
        data.length);
    try {
      buf.writeBytes(data);
      cipher.process(buf);
      return ByteBufUtil.getBytes(buf);
    } finally {
      buf.release();
      cipher.close();
    }
  }

  private static SessionKeys derive(KeyPair server, KeyPair client, long salt)
      throws GeneralSecurityException {
    return SessionKeyExchange.deriveServerSide(server, SERVER, client.getPublic(), CLIENT,
        PROTOCOL, salt, true);
  }

  private static void assertSameKeys(SessionKeys expected, SessionKeys actual) {
    assertArrayEquals(expected.serverToClient().getEncoded(),
        actual.serverToClient().getEncoded());
    assertArrayEquals(expected.serverToClientIv(), actual.serverToClientIv());
    assertArrayEquals(expected.clientToServer().getEncoded(),
        actual.clientToServer().getEncoded());
    assertArrayEquals(expected.clientToServerIv(), actual.clientToServerIv());
    assertArrayEquals(expected.integrityDigest(), actual.integrityDigest());
    assertEquals(expected.serverId(), actual.serverId());
  }

  private static void assertAllDifferent(SessionKeys a, SessionKeys b) {
    assertFalse(Arrays.equals(a.serverToClient().getEncoded(), b.serverToClient().getEncoded()));
    assertFalse(Arrays.equals(a.serverToClientIv(), b.serverToClientIv()));
    assertFalse(Arrays.equals(a.clientToServer().getEncoded(), b.clientToServer().getEncoded()));
    assertFalse(Arrays.equals(a.clientToServerIv(), b.clientToServerIv()));
    assertFalse(Arrays.equals(a.integrityDigest(), b.integrityDigest()));
    assertFalse(a.serverId().equals(b.serverId()));
  }

  private static byte[] ascii(String value) {
    return value.getBytes(StandardCharsets.US_ASCII);
  }
}
