package id.mitmlite;
import android.app.*; import android.content.*; import android.net.Uri; import android.os.*; import android.provider.MediaStore;
import android.text.*; import android.view.*; import android.widget.*;
import java.io.OutputStream; import java.util.*;

public class Main extends Activity {
  final Handler handler = new Handler(Looper.getMainLooper());
  final List<Proxy.Flow> shown = new ArrayList<>();
  String query = ""; int seen = -1; BaseAdapter adapter; Button toggle;

  protected void onCreate(Bundle b) {
    super.onCreate(b);
    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    LinearLayout root = new LinearLayout(this); root.setOrientation(1); root.setFitsSystemWindows(true);
    LinearLayout bar = new LinearLayout(this);
    toggle = button(bar, "Mulai", () -> {
      Intent i = new Intent(this, Proxy.class);
      if (Proxy.running) { Proxy.running = false; stopService(i); } else startForegroundService(i);
    });
    button(bar, "Sertifikat", this::exportCa);
    button(bar, "Hapus", () -> { Proxy.flows.clear(); Proxy.version++; });
    root.addView(bar);
    EditText search = new EditText(this); search.setHint("Cari alamat atau status"); search.setSingleLine();
    search.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
      public void onTextChanged(CharSequence s, int a, int c, int d) { query = s.toString().toLowerCase(); seen = -1; }
      public void afterTextChanged(Editable e) {}
    });
    root.addView(search);
    ListView list = new ListView(this);
    adapter = new BaseAdapter() {
      public int getCount() { return shown.size(); }
      public Object getItem(int i) { return shown.get(i); }
      public long getItemId(int i) { return i; }
      public View getView(int i, View old, ViewGroup parent) {
        TextView t = old != null ? (TextView) old : new TextView(Main.this);
        Proxy.Flow f = shown.get(i);
        String top = f.status + "  " + f.method + "  " + f.ms + " ms  " + f.size / 1024 + " KB\n";
        SpannableString s = new SpannableString(top + f.url);
        int color = f.status.startsWith("2") ? 0xff2e9d57 : f.status.startsWith("3") ? 0xff3b82d6 : 0xffd9534f;
        s.setSpan(new android.text.style.ForegroundColorSpan(color), 0, top.length(), 0);
        s.setSpan(new android.text.style.StyleSpan(1), 0, top.length(), 0);
        t.setText(s); t.setTextSize(16); t.setMaxLines(4); t.setPadding(32, 24, 32, 24);
        return t;
      }
    };
    list.setAdapter(adapter);
    list.setOnItemClickListener((p, v, i, id) -> detail(shown.get(i)));
    root.addView(list); setContentView(root);
    tick();
  }
  Button button(LinearLayout bar, String text, Runnable action) {
    Button b = new Button(this); b.setText(text); b.setOnClickListener(v -> action.run());
    bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1)); return b;
  }
  void tick() {
    toggle.setText(Proxy.running ? "Berhenti" : "Mulai");
    if (seen != Proxy.version) {
      seen = Proxy.version; shown.clear();
      for (Proxy.Flow f : Proxy.flows) if ((f.status + " " + f.url).toLowerCase().contains(query)) shown.add(f);
      adapter.notifyDataSetChanged();
    }
    handler.postDelayed(this::tick, 800);
  }
  void detail(Proxy.Flow f) {
    String text = f.url + "\n\n" + f.detail;
    TextView t = new TextView(this); t.setText(text); t.setTextSize(15); t.setTextIsSelectable(true); t.setPadding(40, 24, 40, 24);
    ScrollView s = new ScrollView(this); s.addView(t);
    new AlertDialog.Builder(this).setView(s).setPositiveButton("Tutup", null)
        .setNeutralButton("Salin", (d, w) -> getSystemService(android.content.ClipboardManager.class)
            .setPrimaryClip(ClipData.newPlainText("flow", text))).show();
  }
  void exportCa() {
    try {
      Ca.load(getFilesDir());
      ContentValues v = new ContentValues();
      v.put(MediaStore.MediaColumns.DISPLAY_NAME, "mitmlite-ca.crt");
      v.put(MediaStore.MediaColumns.MIME_TYPE, "application/x-x509-ca-cert");
      Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
      try (OutputStream o = getContentResolver().openOutputStream(uri)) { o.write(Ca.cert.getEncoded()); }
      Toast.makeText(this, "Tersimpan di folder Download", 1).show();
    } catch (Exception e) { Toast.makeText(this, e.toString(), 1).show(); }
  }
}
