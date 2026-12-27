package org.b3log.siyuan;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CloudBackupVaultStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final class JvmAesGcmCipher implements CloudBackupVaultStore.KeyCipher {
        private final SecretKey key;
        private final SecureRandom random = new SecureRandom();

        JvmAesGcmCipher() throws Exception {
            final KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(256);
            this.key = kg.generateKey();
        }

        @Override
        public CloudBackupVaultStore.EncryptedPayload encrypt(final byte[] plaintext) throws Exception {
            final byte[] iv = new byte[12];
            random.nextBytes(iv);
            final Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new CloudBackupVaultStore.EncryptedPayload(iv, c.doFinal(plaintext));
        }

        @Override
        public byte[] decrypt(final byte[] iv, final byte[] ciphertext) throws Exception {
            final Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return c.doFinal(ciphertext);
        }
    }

    @Test
    public void encryptsSecretsAtRestAndMasksPublicMetadata() throws Exception {
        final CloudBackupVaultStore store = new CloudBackupVaultStore(tmp.getRoot(), new JvmAesGcmCipher());
        final byte[] mk = new byte[32];
        for (int i = 0; i < mk.length; i++) mk[i] = (byte) (i + 1);
        final String mkB64 = Base64.getEncoder().encodeToString(mk);

        final CloudBackupVaultStore.StoredConfig cfg = new CloudBackupVaultStore.StoredConfig();
        cfg.region = "cn-chengdu";
        cfg.endpoint = "oss-cn-chengdu.aliyuncs.com";
        cfg.bucket = "demo-bucket";
        cfg.keyPrefix = "youthlite-backup-test/android";
        cfg.repoID = "repo-android-29";
        cfg.accessKeyId = "LTAI5tAndroidTestAK1234";
        cfg.accessKeySecret = "AndroidSecretKey987654321000";
        cfg.masterKeyBase64 = mkB64;

        store.save(cfg);

        // 1. 磁盘文件不含明文凭据或主密钥
        final String raw = new String(Files.readAllBytes(store.getStoreFile().toPath()), StandardCharsets.UTF_8);
        assertFalse(raw.contains(cfg.accessKeyId));
        assertFalse(raw.contains(cfg.accessKeySecret));
        assertFalse(raw.contains(mkB64));

        // 2. 公开配置 JSON 仅展示脱敏提示，不含任何密钥
        final String pubJson = store.publicConfigJson();
        assertFalse(pubJson.contains(cfg.accessKeyId));
        assertFalse(pubJson.contains(cfg.accessKeySecret));
        assertFalse(pubJson.contains(mkB64));
        final JSONObject pub = new JSONObject(pubJson);
        assertEquals("LTAI5t***1234", pub.getString("accessKeyIdHint"));
        assertTrue(pub.getBoolean("hasCredentials"));
        assertTrue(pub.getBoolean("vaultUnlocked"));

        // 3. 重新加载完整解密
        final CloudBackupVaultStore.StoredConfig loaded = store.load();
        assertNotNull(loaded);
        assertEquals(cfg.accessKeyId, loaded.accessKeyId);
        assertEquals(cfg.accessKeySecret, loaded.accessKeySecret);
        assertEquals(mkB64, loaded.masterKeyBase64);

        // 4. 部分更新（不传 AK/SK）保留既有凭据
        final JSONObject partial = new JSONObject();
        partial.put("keyPrefix", "");
        final CloudBackupVaultStore.StoredConfig merged = CloudBackupVaultStore.merge(loaded, partial);
        assertEquals("", merged.keyPrefix);
        assertEquals(cfg.accessKeyId, merged.accessKeyId);
        assertEquals(cfg.accessKeySecret, merged.accessKeySecret);
        assertEquals(mkB64, merged.masterKeyBase64);
    }

    @Test
    public void rejectsTamperedCiphertext() throws Exception {
        final CloudBackupVaultStore store = new CloudBackupVaultStore(tmp.getRoot(), new JvmAesGcmCipher());
        final CloudBackupVaultStore.StoredConfig cfg = new CloudBackupVaultStore.StoredConfig();
        cfg.region = "cn-chengdu";
        cfg.bucket = "demo-bucket";
        cfg.accessKeyId = "LTAI5tTamperTest0000";
        cfg.accessKeySecret = "TamperSecret0000000000000000";
        store.save(cfg);

        final JSONObject obj = new JSONObject(new String(Files.readAllBytes(store.getStoreFile().toPath()), StandardCharsets.UTF_8));
        final byte[] ct = Base64.getDecoder().decode(obj.getString("ciphertextBase64"));
        ct[ct.length - 1] ^= 0x55;
        obj.put("ciphertextBase64", Base64.getEncoder().encodeToString(ct));
        Files.write(store.getStoreFile().toPath(), obj.toString().getBytes(StandardCharsets.UTF_8));

        try {
            store.load();
            fail("expected tampered keystore ciphertext to fail GCM authentication");
        } catch (final Exception expected) {
            // expected
        }
    }
}
