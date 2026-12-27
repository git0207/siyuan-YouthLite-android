package org.b3log.siyuan;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 使用 Android Keystore (AES-256-GCM) 在应用私有目录中加密保存阿里云 OSS 凭据与 32 字节备份主密钥。
 * 凭据绝不写入笔记工作空间 data/、日志或返回给 WebView 前端。
 */
public final class CloudBackupVaultStore {
    private static final int FORMAT_VERSION = 1;
    private static final String KEY_ALIAS = "youthlite_cloud_backup_v1";
    private static final String STORE_FILE = "youth-cloud-backup.keystore.json";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    public interface KeyCipher {
        EncryptedPayload encrypt(byte[] plaintext) throws Exception;

        byte[] decrypt(byte[] iv, byte[] ciphertext) throws Exception;
    }

    public static final class EncryptedPayload {
        public final byte[] iv;
        public final byte[] ciphertext;

        public EncryptedPayload(final byte[] iv, final byte[] ciphertext) {
            this.iv = iv;
            this.ciphertext = ciphertext;
        }
    }

    public static final class StoredConfig {
        public String region = "";
        public String endpoint = "";
        public String bucket = "";
        public String keyPrefix = "";
        public String repoID = "";
        public String accessKeyId = "";
        public String accessKeySecret = "";
        public String masterKeyBase64 = "";
        public long updatedAt = 0;

        public boolean hasCredentials() {
            return !accessKeyId.isEmpty() && !accessKeySecret.isEmpty();
        }

        public boolean vaultUnlocked() {
            if (repoID.isEmpty() || masterKeyBase64.isEmpty()) {
                return false;
            }
            try {
                return Base64.getDecoder().decode(masterKeyBase64).length == 32;
            } catch (final Exception e) {
                return false;
            }
        }

        public JSONObject toPublicJSON() throws Exception {
            final JSONObject pub = new JSONObject();
            pub.put("version", FORMAT_VERSION);
            pub.put("region", region);
            pub.put("endpoint", endpoint);
            pub.put("bucket", bucket);
            pub.put("keyPrefix", keyPrefix);
            pub.put("repoID", repoID);
            pub.put("accessKeyIdHint", maskAccessKeyID(accessKeyId));
            pub.put("hasCredentials", hasCredentials());
            pub.put("vaultUnlocked", vaultUnlocked());
            pub.put("updatedAt", updatedAt);
            return pub;
        }
    }

    private static final class AndroidKeyStoreCipher implements KeyCipher {
        private SecretKey getOrCreateKey() throws Exception {
            final KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) {
                final KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
                if (entry instanceof KeyStore.SecretKeyEntry) {
                    return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                }
            }
            final KeyGenerator keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            final KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build();
            keyGenerator.init(spec);
            return keyGenerator.generateKey();
        }

        @Override
        public EncryptedPayload encrypt(final byte[] plaintext) throws Exception {
            final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            final byte[] ciphertext = cipher.doFinal(plaintext);
            return new EncryptedPayload(cipher.getIV(), ciphertext);
        }

        @Override
        public byte[] decrypt(final byte[] iv, final byte[] ciphertext) throws Exception {
            final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(ciphertext);
        }
    }

    private final File storeFile;
    private final KeyCipher cipher;

    public CloudBackupVaultStore(final File privateFilesDir) {
        this(privateFilesDir, new AndroidKeyStoreCipher());
    }

    public CloudBackupVaultStore(final File privateFilesDir, final KeyCipher cipher) {
        this.storeFile = new File(privateFilesDir, STORE_FILE);
        this.cipher = cipher;
    }

    public File getStoreFile() {
        return storeFile;
    }

    public static String maskAccessKeyID(final String ak) {
        if (ak == null) {
            return "";
        }
        final String s = ak.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.length() <= 8) {
            return s.substring(0, Math.min(2, s.length())) + "***";
        }
        return s.substring(0, 6) + "***" + s.substring(s.length() - 4);
    }

    public synchronized StoredConfig load() throws Exception {
        if (!storeFile.isFile()) {
            return null;
        }
        final String raw = new String(Files.readAllBytes(storeFile.toPath()), StandardCharsets.UTF_8);
        final JSONObject obj = new JSONObject(raw);
        if (obj.optInt("version", 0) != FORMAT_VERSION) {
            throw new IllegalStateException("unsupported keystore config version");
        }
        final byte[] iv = Base64.getDecoder().decode(obj.getString("ivBase64"));
        final byte[] ct = Base64.getDecoder().decode(obj.getString("ciphertextBase64"));
        final byte[] plain = cipher.decrypt(iv, ct);
        final JSONObject secrets = new JSONObject(new String(plain, StandardCharsets.UTF_8));

        final StoredConfig cfg = new StoredConfig();
        cfg.region = obj.optString("region", "").trim();
        cfg.endpoint = obj.optString("endpoint", "").trim();
        cfg.bucket = obj.optString("bucket", "").trim();
        cfg.keyPrefix = trimSlashes(obj.optString("keyPrefix", ""));
        cfg.repoID = obj.optString("repoID", "").trim();
        cfg.updatedAt = obj.optLong("updatedAt", 0);
        cfg.accessKeyId = secrets.optString("accessKeyId", "").trim();
        cfg.accessKeySecret = secrets.optString("accessKeySecret", "").trim();
        cfg.masterKeyBase64 = secrets.optString("masterKeyBase64", "").trim();
        return cfg;
    }

    public synchronized void save(final StoredConfig cfg) throws Exception {
        final File parent = storeFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("unable to create private config directory");
        }
        final JSONObject secrets = new JSONObject();
        secrets.put("accessKeyId", cfg.accessKeyId == null ? "" : cfg.accessKeyId.trim());
        secrets.put("accessKeySecret", cfg.accessKeySecret == null ? "" : cfg.accessKeySecret.trim());
        secrets.put("masterKeyBase64", cfg.masterKeyBase64 == null ? "" : cfg.masterKeyBase64.trim());

        final EncryptedPayload enc = cipher.encrypt(secrets.toString().getBytes(StandardCharsets.UTF_8));
        final long now = System.currentTimeMillis();
        cfg.updatedAt = now;

        final JSONObject persisted = new JSONObject();
        persisted.put("version", FORMAT_VERSION);
        persisted.put("region", cfg.region == null ? "" : cfg.region.trim());
        persisted.put("endpoint", cfg.endpoint == null ? "" : cfg.endpoint.trim());
        persisted.put("bucket", cfg.bucket == null ? "" : cfg.bucket.trim());
        persisted.put("keyPrefix", trimSlashes(cfg.keyPrefix));
        persisted.put("repoID", cfg.repoID == null ? "" : cfg.repoID.trim());
        persisted.put("accessKeyIdHint", maskAccessKeyID(cfg.accessKeyId));
        persisted.put("ivBase64", Base64.getEncoder().encodeToString(enc.iv));
        persisted.put("ciphertextBase64", Base64.getEncoder().encodeToString(enc.ciphertext));
        persisted.put("updatedAt", now);

        final File tmp = new File(parent, STORE_FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(persisted.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (storeFile.exists() && !storeFile.delete()) {
            throw new IllegalStateException("unable to replace keystore config file");
        }
        if (!tmp.renameTo(storeFile)) {
            throw new IllegalStateException("unable to commit keystore config file");
        }
    }

    public synchronized String publicConfigJson() {
        try {
            final StoredConfig cfg = load();
            if (cfg == null) {
                return "{}";
            }
            return cfg.toPublicJSON().toString();
        } catch (final Exception e) {
            return "{}";
        }
    }

    public static StoredConfig merge(final StoredConfig existing, final JSONObject input) {
        final StoredConfig out = new StoredConfig();
        if (existing != null) {
            out.region = existing.region;
            out.endpoint = existing.endpoint;
            out.bucket = existing.bucket;
            out.keyPrefix = existing.keyPrefix;
            out.repoID = existing.repoID;
            out.accessKeyId = existing.accessKeyId;
            out.accessKeySecret = existing.accessKeySecret;
            out.masterKeyBase64 = existing.masterKeyBase64;
        }
        final String region = input.optString("region", "").trim();
        if (!region.isEmpty()) out.region = region;
        final String endpoint = input.optString("endpoint", "").trim();
        if (!endpoint.isEmpty()) out.endpoint = endpoint;
        final String bucket = input.optString("bucket", "").trim();
        if (!bucket.isEmpty()) out.bucket = bucket;
        if (input.has("keyPrefix")) {
            out.keyPrefix = trimSlashes(input.optString("keyPrefix", ""));
        }
        final String repoID = input.optString("repoID", "").trim();
        if (!repoID.isEmpty()) out.repoID = repoID;
        final String ak = input.optString("accessKeyId", "").trim();
        if (!ak.isEmpty()) out.accessKeyId = ak;
        final String sk = input.optString("accessKeySecret", "").trim();
        if (!sk.isEmpty()) out.accessKeySecret = sk;
        return out;
    }

    private static String trimSlashes(final String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.startsWith("/")) t = t.substring(1);
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }
}
