import com.android.apksig.ApkVerifier;

import java.io.File;

/** 校验 APK 签名方案（v2 / v3）。 */
public final class VerifyApk {
    public static void main(String[] args) throws Exception {
        ApkVerifier.Result r = new ApkVerifier.Builder(new File(args[0])).build().verify();
        System.out.println("verified=" + r.isVerified());
        System.out.println("v1=" + r.isVerifiedUsingV1Scheme()
                + " v2=" + r.isVerifiedUsingV2Scheme()
                + " v3=" + r.isVerifiedUsingV3Scheme());
        if (r.getSignerCertificates() != null && !r.getSignerCertificates().isEmpty()) {
            System.out.println("signers=" + r.getSignerCertificates().size()
                    + " subject=" + r.getSignerCertificates().get(0).getSubjectDN());
        }
        if (!r.getAllErrors().isEmpty()) {
            System.out.println("errors=" + r.getAllErrors());
        }
    }
}
