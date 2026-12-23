package id.mitmlite;
import java.io.*; import java.math.BigInteger; import java.security.*; import java.security.cert.X509Certificate;
import java.util.*; import javax.net.ssl.*;
import org.bouncycastle.asn1.x500.X500Name; import org.bouncycastle.asn1.x509.*;
import org.bouncycastle.cert.jcajce.*; import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

class Ca {
  static final char[] PW = "local".toCharArray();
  static PrivateKey key; static X509Certificate cert; static KeyPair leaf;
  static final Map<String, SSLContext> cache = new HashMap<>();

  static KeyPair pair() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048); return g.generateKeyPair();
  }
  static synchronized void load(File dir) throws Exception {
    if (cert != null) return;
    File f = new File(dir, "ca.p12"); KeyStore ks = KeyStore.getInstance("PKCS12");
    if (f.exists()) {
      try (InputStream in = new FileInputStream(f)) { ks.load(in, PW); }
    } else {
      KeyPair p = pair(); ks.load(null, null);
      ks.setKeyEntry("ca", p.getPrivate(), PW, new X509Certificate[]{make("MitmLite CA", p.getPublic(), p.getPrivate(), true)});
      try (OutputStream out = new FileOutputStream(f)) { ks.store(out, PW); }
    }
    key = (PrivateKey) ks.getKey("ca", PW); cert = (X509Certificate) ks.getCertificate("ca"); leaf = pair();
  }
  static X509Certificate make(String name, PublicKey pub, PrivateKey signer, boolean isCa) throws Exception {
    long now = System.currentTimeMillis(), day = 86400000L;
    X500Name subject = new X500Name("CN=" + (isCa ? name : "leaf"));
    JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(new X500Name("CN=MitmLite CA"),
        new BigInteger(63, new SecureRandom()), new Date(now - day), new Date(now + day * (isCa ? 730 : 390)), subject, pub);
    b.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
    if (isCa) b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
    else {
      int type = name.matches("[0-9.]+") || name.contains(":") ? GeneralName.iPAddress : GeneralName.dNSName;
      b.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName(type, name)));
      b.addExtension(Extension.extendedKeyUsage, false, new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
    }
    return new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder("SHA256withRSA").build(signer)));
  }
  static synchronized SSLContext forHost(String host) throws Exception {
    SSLContext c = cache.get(host);
    if (c != null) return c;
    KeyStore ks = KeyStore.getInstance("PKCS12"); ks.load(null, null);
    ks.setKeyEntry("k", leaf.getPrivate(), PW, new X509Certificate[]{make(host, leaf.getPublic(), key, false), cert});
    KeyManagerFactory kf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kf.init(ks, PW);
    c = SSLContext.getInstance("TLS"); c.init(kf.getKeyManagers(), null, null); cache.put(host, c); return c;
  }
}
