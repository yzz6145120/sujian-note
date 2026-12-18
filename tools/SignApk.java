import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Collections;

/** 用 apksig 给 APK 做 v2 + v3 签名（无 v1，targetSdk 35 不需要）。 */
public final class SignApk {
    public static void main(String[] args) throws Exception {
        // 参数: in.apk out.apk keystore storePass alias keyPass [signerName]
        String in = args[0], out = args[1], ksPath = args[2];
        char[] storePass = args[3].toCharArray();
        String alias = args[4];
        char[] keyPass = args[5].toCharArray();
        String name = args.length > 6 ? args[6] : "SUJIAN";

        KeyStore ks = KeyStore.getInstance("PKCS12");
        FileInputStream fis = new FileInputStream(ksPath);
        try {
            ks.load(fis, storePass);
        } finally {
            fis.close();
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, keyPass);
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        if (key == null || cert == null) {
            throw new IllegalStateException("keystore 里找不到别名: " + alias);
        }
        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder(
                name, key, Collections.singletonList(cert)).build();
        ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(sc))
                .setInputApk(new File(in))
                .setOutputApk(new File(out))
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build();
        signer.sign();
        System.out.println("signed: " + out);
    }
}
