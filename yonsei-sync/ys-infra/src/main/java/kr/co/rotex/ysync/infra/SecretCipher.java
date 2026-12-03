package kr.co.rotex.ysync.infra;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 비밀번호 AES-GCM 암호화. 키는 PC 식별값(컴퓨터명+사용자)에서 파생하므로
 * 설정 파일을 다른 PC로 복사하면 복호화되지 않는다. (후속: JNA DPAPI로 교체 가능)
 */
public final class SecretCipher {
    private static final String PREFIX = "enc1:";
    private final SecretKey key;

    public SecretCipher() { this(machineSeed()); }

    public SecretCipher(String seed) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("ysync|" + seed).getBytes(StandardCharsets.UTF_8));
            this.key = new SecretKeySpec(h, "AES");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String machineSeed() {
        String host = System.getenv("COMPUTERNAME");
        return (host == null ? "host" : host) + "|" + System.getProperty("user.name");
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array();
            return PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new IllegalStateException("암호화 실패", e);
        }
    }

    public String decrypt(String enc) {
        if (enc == null || enc.isEmpty()) return "";
        if (!enc.startsWith(PREFIX)) throw new IllegalArgumentException("암호화되지 않은 값");
        try {
            byte[] all = Base64.getDecoder().decode(enc.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("복호화 실패(다른 PC/계정에서 만든 설정일 수 있음)", e);
        }
    }
}
