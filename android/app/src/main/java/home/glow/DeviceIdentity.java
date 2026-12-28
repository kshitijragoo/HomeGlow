package home.glow;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;

/** The private phone key is generated inside Android Keystore and never exported. */
final class DeviceIdentity {
  private static final String ALIAS = "home-glow-approved-phone-v1";

  private static synchronized KeyStore store() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (!store.containsAlias(ALIAS)) {
      KeyPairGenerator generator =
          KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
      generator.initialize(
          new KeyGenParameterSpec.Builder(
                  ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
              .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
              .setDigests(KeyProperties.DIGEST_SHA256)
              .build());
      generator.generateKeyPair();
    }
    return store;
  }

  static String publicKey() throws Exception {
    return Base64.encodeToString(
        store().getCertificate(ALIAS).getPublicKey().getEncoded(), Base64.NO_WRAP);
  }

  static String hex(byte[] bytes) {
    StringBuilder result = new StringBuilder();
    for (byte b : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
    return result.toString();
  }

  static void sign(HttpURLConnection connection, String method, String path, byte[] body)
      throws Exception {
    KeyStore store = store();
    String id =
        hex(
            MessageDigest.getInstance("SHA-256")
                .digest(store.getCertificate(ALIAS).getPublicKey().getEncoded()));
    String stamp = Long.toString(System.currentTimeMillis() / 1000);
    byte[] bytes = new byte[16];
    new SecureRandom().nextBytes(bytes);
    String nonce = hex(bytes);
    String canonical =
        "HOME-GLOW-1\n"
            + id
            + "\n"
            + stamp
            + "\n"
            + nonce
            + "\n"
            + method
            + "\n"
            + path
            + "\n"
            + hex(MessageDigest.getInstance("SHA-256").digest(body));
    Signature signer = Signature.getInstance("SHA256withECDSA");
    signer.initSign((PrivateKey) store.getKey(ALIAS, null));
    signer.update(canonical.getBytes(StandardCharsets.UTF_8));
    connection.setRequestProperty("X-Glow-Device", id);
    connection.setRequestProperty("X-Glow-Timestamp", stamp);
    connection.setRequestProperty("X-Glow-Nonce", nonce);
    connection.setRequestProperty(
        "X-Glow-Signature", Base64.encodeToString(signer.sign(), Base64.NO_WRAP));
  }
}
