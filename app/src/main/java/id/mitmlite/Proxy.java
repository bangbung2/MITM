package id.mitmlite;
import android.app.*; import android.content.Intent; import android.os.IBinder;
import java.io.*; import java.net.*; import java.util.*; import java.util.concurrent.*; import java.util.zip.GZIPInputStream;
import javax.net.ssl.*; import org.json.*;

public class Proxy extends Service {
  static class Flow { String method, url, status, detail; long ms; int size; }
  static final List<Flow> flows = new CopyOnWriteArrayList<>();
  static volatile int version; static volatile boolean running;
  static final int CAP = 256 * 1024;
  ServerSocket server; final ExecutorService pool = Executors.newCachedThreadPool();

  public IBinder onBind(Intent i) { return null; }
  public int onStartCommand(Intent i, int flags, int id) {
    getSystemService(NotificationManager.class).createNotificationChannel(
        new NotificationChannel("p", "Proxy", NotificationManager.IMPORTANCE_LOW));
    startForeground(1, new Notification.Builder(this, "p").setSmallIcon(android.R.drawable.ic_menu_view)
        .setContentTitle("MitmLite aktif di 127.0.0.1:8080").build());
    if (!running) {
      running = true;
      pool.execute(() -> {
        try {
          Ca.load(getFilesDir());
          server = new ServerSocket(8080, 50, InetAddress.getByName("127.0.0.1"));
          while (running) { Socket s = server.accept(); pool.execute(() -> handle(s)); }
        } catch (Exception e) { running = false; version++; }
      });
    }
    return START_NOT_STICKY;
  }
  public void onDestroy() {
    running = false;
    try { if (server != null) server.close(); } catch (IOException ignored) {}
  }

  static String line(InputStream in) throws IOException {
    StringBuilder s = new StringBuilder(); int c;
    while ((c = in.read()) != -1 && c != '\n') {
      if (c != '\r') s.append((char) c);
      if (s.length() > 32768) throw new IOException("header terlalu panjang");
    }
    if (c == -1 && s.length() == 0) throw new EOFException();
    return s.toString();
  }

  void handle(Socket client) {
    Flow f = null;
    try (Socket raw = client) {
      Socket c = raw; c.setSoTimeout(30000);
      InputStream in = c.getInputStream();
      String[] req = line(in).split(" ");
      String host = null; int port = 443;
      if (req[0].equals("CONNECT")) {
        URI u = new URI("//" + req[1]); host = u.getHost(); port = u.getPort();
        while (!line(in).isEmpty()) {}
        c.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes());
        SSLSocket tls = (SSLSocket) Ca.forHost(host).getSocketFactory().createSocket(c, host, port, true);
        tls.setUseClientMode(false); c = tls; in = c.getInputStream();
        req = line(in).split(" ");
      }
      boolean secure = host != null;
      URI u = secure ? null : new URI(req[1]);
      String path = req[1];
      if (!secure) {
        host = u.getHost(); port = u.getPort() < 0 ? 80 : u.getPort();
        path = (u.getRawPath().isEmpty() ? "/" : u.getRawPath()) + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
      }
      StringBuilder shown = new StringBuilder(), sent = new StringBuilder(req[0] + " " + path + " HTTP/1.1\r\n");
      int length = 0; boolean upgrade = false; String h;
      while (!(h = line(in)).isEmpty()) {
        shown.append(h).append('\n');
        String low = h.toLowerCase(Locale.ROOT);
        if (low.startsWith("content-length:")) length = Integer.parseInt(h.substring(15).trim());
        if (low.startsWith("transfer-encoding:")) throw new IOException("request chunked belum didukung");
        if (low.startsWith("upgrade:")) upgrade = true;
        if (!low.startsWith("connection:") && !low.startsWith("proxy-connection:") && !low.startsWith("accept-encoding:"))
          sent.append(h).append("\r\n");
      }
      sent.append(upgrade ? "Connection: Upgrade\r\n\r\n" : "Accept-Encoding: identity\r\nConnection: close\r\n\r\n");
      if (length < 0 || length > 8 * 1024 * 1024) throw new IOException("body terlalu besar");
      byte[] body = new byte[length]; new DataInputStream(in).readFully(body);

      f = new Flow(); f.method = req[0]; f.status = "…";
      f.url = (secure ? "https://" : "http://") + host + (port == 80 || port == 443 ? "" : ":" + port) + path;
      f.detail = "REQUEST\n" + shown + "\n" + pretty(body);
      flows.add(0, f); if (flows.size() > 200) flows.remove(flows.size() - 1);
      version++;
      long start = System.currentTimeMillis();

      try (Socket s = secure ? SSLSocketFactory.getDefault().createSocket(host, port) : new Socket(host, port)) {
        if (secure) {
          SSLParameters p = ((SSLSocket) s).getSSLParameters();
          p.setEndpointIdentificationAlgorithm("HTTPS"); ((SSLSocket) s).setSSLParameters(p);
        }
        s.setSoTimeout(30000);
        OutputStream up = s.getOutputStream(), down = c.getOutputStream();
        up.write(sent.toString().getBytes("ISO-8859-1")); up.write(body);
        InputStream res = new BufferedInputStream(s.getInputStream());
        StringBuilder head = new StringBuilder(); boolean chunked = false, gzip = false;
        String first = line(res); f.status = first.split(" ")[1];
        down.write((first + "\r\n").getBytes("ISO-8859-1"));
        while (!(h = line(res)).isEmpty()) {
          String low = h.toLowerCase(Locale.ROOT);
          chunked |= low.startsWith("transfer-encoding:") && low.contains("chunked");
          gzip |= low.startsWith("content-encoding:") && low.contains("gzip");
          head.append(h).append('\n');
          if (upgrade || !low.startsWith("connection:")) down.write((h + "\r\n").getBytes("ISO-8859-1"));
        }
        down.write((upgrade ? "\r\n" : "Connection: close\r\n\r\n").getBytes());
        if (upgrade) {
          f.detail += "\n\nWEBSOCKET (isi tidak direkam)"; version++;
          s.setSoTimeout(0); c.setSoTimeout(0);
          InputStream from = in;
          pool.execute(() -> { try { copy(from, up); } catch (Exception ignored) {} });
        }
        ByteArrayOutputStream kept = new ByteArrayOutputStream(); byte[] buf = new byte[16384]; int n;
        while ((n = res.read(buf)) != -1) {
          down.write(buf, 0, n); down.flush(); f.size += n;
          if (kept.size() < CAP) kept.write(buf, 0, n);
        }
        byte[] out = kept.toByteArray();
        try {
          if (chunked) out = dechunk(out);
          if (gzip) { ByteArrayOutputStream plain = new ByteArrayOutputStream(); InputStream z = new GZIPInputStream(new ByteArrayInputStream(out)); byte[] t = new byte[8192]; int m; while ((m = z.read(t)) != -1 && plain.size() < CAP) plain.write(t, 0, m); out = plain.toByteArray(); }
        } catch (Exception ignored) {}
        f.detail += "\n\nRESPONSE " + f.status + "\n" + head + "\n" + pretty(out);
      }
      f.ms = System.currentTimeMillis() - start; version++;
    } catch (Exception e) {
      if (f != null) { if (f.status.equals("…")) f.status = "GAGAL"; f.detail += "\n\n" + e; version++; }
    }
  }
  static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] b = new byte[8192]; int n;
    while ((n = in.read(b)) != -1) { out.write(b, 0, n); out.flush(); }
  }
  static byte[] dechunk(byte[] data) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(data)); ByteArrayOutputStream out = new ByteArrayOutputStream();
    int size;
    while ((size = Integer.parseInt(line(in).split(";")[0].trim(), 16)) > 0) {
      byte[] part = new byte[Math.min(size, in.available())]; in.readFully(part); out.write(part); if (part.length < size) break; line(in);
    }
    return out.toByteArray();
  }
  static String pretty(byte[] b) {
    String s = new String(b, 0, Math.min(b.length, 60000));
    try {
      if (s.startsWith("{")) return new JSONObject(s).toString(2);
      if (s.startsWith("[")) return new JSONArray(s).toString(2);
    } catch (JSONException ignored) {}
    return s;
  }
}
