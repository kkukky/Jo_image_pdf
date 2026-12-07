package com.jo.imagepdf;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int REQ_PICK = 1;
    private static final int BLUE = 0xFF2563EB;

    static class Item {
        File file;
        Bitmap thumb;
        long size;
    }

    private final ArrayList<Item> items = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private int seq = 0;
    private boolean busy = false;
    private Uri lastPdf;

    private TextView statusView;
    private TextView progressView;
    private TextView resultView;
    private Button pickBtn;
    private Button clearBtn;
    private Button makeBtn;
    private Button openBtn;
    private Button shareBtn;
    private Button folderBtn;
    private LinearLayout resultBox;
    private Adapter adapter;

    // ───────────────────────── 생명주기 ─────────────────────────

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        clearCache();
        buildUi();
        refresh();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        ArrayList<Uri> uris = new ArrayList<>();
        ClipData cd = data.getClipData();
        if (cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) {
                Uri u = cd.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        importUris(uris);
    }

    // ───────────────────────── 공유 받기 ─────────────────────────

    @SuppressWarnings("deprecation")
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("handled", false)) return;
        String action = intent.getAction();
        boolean single = Intent.ACTION_SEND.equals(action);
        boolean multi = Intent.ACTION_SEND_MULTIPLE.equals(action);
        if (!single && !multi) return;

        ArrayList<Uri> uris = new ArrayList<>();
        try {
            if (single) {
                Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) uris.add(u);
            } else {
                ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) uris.addAll(list);
            }
        } catch (Exception ignored) {
            // 아래 ClipData로 다시 시도
        }
        if (uris.isEmpty()) {
            ClipData cd = intent.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            }
        }
        intent.putExtra("handled", true);
        if (uris.isEmpty()) {
            toast("공유로 받은 사진이 없습니다");
            return;
        }
        importUris(uris);
    }

    private void importUris(final List<Uri> uris) {
        if (uris.isEmpty()) return;
        setBusy(true);
        final int total = uris.size();
        io.execute(() -> {
            int failed = 0;
            int count = 0;
            for (Uri u : uris) {
                count++;
                final int shown = count;
                ui.post(() -> showProgress("사진 불러오는 중… " + shown + "/" + total));
                Item it = null;
                try {
                    it = copyAndThumb(u);
                } catch (Throwable e) {
                    it = null;
                }
                if (it == null) {
                    failed++;
                } else {
                    final Item added = it;
                    ui.post(() -> {
                        items.add(added);
                        refresh();
                    });
                }
            }
            final int failedCount = failed;
            ui.post(() -> {
                hideProgress();
                setBusy(false);
                if (failedCount > 0) toast(failedCount + "장은 불러오지 못했습니다");
            });
        });
    }

    /** 공유 권한이 사라져도 되도록 사진을 앱 안으로 복사하고 미리보기를 만든다. */
    private Item copyAndThumb(Uri u) throws Exception {
        File dir = new File(getCacheDir(), "in");
        dir.mkdirs();
        File f = new File(dir, "img_" + (seq++) + ".bin");
        try (InputStream in = getContentResolver().openInputStream(u);
             OutputStream out = new FileOutputStream(f)) {
            if (in == null) return null;
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
        }
        Bitmap th = ImageUtil.decodeScaled(f, 200);
        if (th == null) {
            f.delete();
            return null;
        }
        Item it = new Item();
        it.file = f;
        it.thumb = th;
        it.size = f.length();
        return it;
    }

    private void clearCache() {
        File[] fs = new File(getCacheDir(), "in").listFiles();
        if (fs != null) {
            for (File f : fs) f.delete();
        }
    }

    // ───────────────────────── PDF 만들기 ─────────────────────────

    private void createPdf() {
        if (items.isEmpty() || busy) return;
        final ArrayList<File> files = new ArrayList<>();
        for (Item it : items) files.add(it.file);
        final int pages = files.size();
        final String name = "사진모음_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(new Date()) + ".pdf";

        setBusy(true);
        resultBox.setVisibility(View.GONE);
        showProgress("PDF 만드는 중… 0/" + pages);

        io.execute(() -> {
            Uri uri = null;
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new IllegalStateException("다운로드 폴더에 파일을 만들지 못했습니다");

                long bytes;
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new IllegalStateException("파일을 열지 못했습니다");
                    bytes = PdfWriter.write(files, os, (d, t) ->
                            ui.post(() -> showProgress("PDF 만드는 중… " + d + "/" + t)));
                }

                ContentValues ready = new ContentValues();
                ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, ready, null, null);

                final Uri savedUri = uri;
                final long savedBytes = bytes;
                ui.post(() -> {
                    lastPdf = savedUri;
                    resultView.setText("✅ 저장 완료\n다운로드 폴더 / " + name + "\n"
                            + pages + "쪽 · " + fmtSize(savedBytes));
                    resultBox.setVisibility(View.VISIBLE);
                    hideProgress();
                    setBusy(false);
                });
            } catch (Throwable e) {
                if (uri != null) {
                    try {
                        getContentResolver().delete(uri, null, null);
                    } catch (Exception ignored) {
                        // 정리 실패는 무시
                    }
                }
                final String msg = String.valueOf(e.getMessage());
                ui.post(() -> {
                    hideProgress();
                    setBusy(false);
                    toast("PDF 만들기 실패: " + msg);
                });
            }
        });
    }

    private void openPdf() {
        if (lastPdf == null) return;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(lastPdf, "application/pdf");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            toast("PDF를 열 수 있는 앱이 없습니다");
        }
    }

    private void sharePdf() {
        if (lastPdf == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("application/pdf");
        i.putExtra(Intent.EXTRA_STREAM, lastPdf);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "PDF 공유"));
    }

    private void openDownloads() {
        try {
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (ActivityNotFoundException e) {
            toast("다운로드 폴더를 열 수 없습니다. '내 파일' 앱에서 확인해 주세요");
        }
    }

    // ───────────────────────── 화면 ─────────────────────────

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF3F4F6);

        // 머리글: 제목 + 버전
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(BLUE);
        header.setPadding(dp(16), dp(14), dp(16), dp(14));
        header.addView(text("사진 → PDF", 20, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, WRAP, 1f));
        header.addView(text(versionText(), 12, 0xFFDBEAFE, false));
        root.addView(header, new LinearLayout.LayoutParams(MATCH, WRAP));

        // 상태 안내
        statusView = text("", 15, 0xFF111827, true);
        statusView.setPadding(dp(16), dp(12), dp(16), dp(8));
        root.addView(statusView, new LinearLayout.LayoutParams(MATCH, WRAP));

        // 사진 직접 선택 / 모두 지우기
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setPadding(dp(12), 0, dp(12), dp(8));
        pickBtn = button("사진 직접 선택", Color.WHITE, 0xFF111827);
        clearBtn = button("모두 지우기", Color.WHITE, 0xFFB91C1C);
        topRow.addView(pickBtn, weighted());
        topRow.addView(clearBtn, weighted());
        root.addView(topRow, new LinearLayout.LayoutParams(MATCH, WRAP));

        // 받은 사진 목록
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(dp(6));
        lv.setPadding(dp(12), 0, dp(12), dp(8));
        lv.setClipToPadding(false);
        adapter = new Adapter();
        lv.setAdapter(adapter);
        root.addView(lv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        // 아래: 진행 표시, PDF 만들기, 결과
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(Color.WHITE);
        bottom.setPadding(dp(12), dp(10), dp(12), dp(12));

        progressView = text("", 14, BLUE, true);
        progressView.setGravity(Gravity.CENTER);
        progressView.setVisibility(View.GONE);
        progressView.setPadding(0, 0, 0, dp(8));
        bottom.addView(progressView, new LinearLayout.LayoutParams(MATCH, WRAP));

        makeBtn = button("PDF 만들기", BLUE, Color.WHITE);
        makeBtn.setTextSize(17);
        bottom.addView(makeBtn, new LinearLayout.LayoutParams(MATCH, WRAP));

        resultBox = new LinearLayout(this);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        resultBox.setVisibility(View.GONE);
        resultBox.setPadding(0, dp(10), 0, 0);
        resultView = text("", 14, 0xFF065F46, false);
        resultBox.addView(resultView, new LinearLayout.LayoutParams(MATCH, WRAP));
        LinearLayout resultRow = new LinearLayout(this);
        resultRow.setOrientation(LinearLayout.HORIZONTAL);
        resultRow.setPadding(0, dp(6), 0, 0);
        openBtn = button("열기", 0xFFE5E7EB, 0xFF111827);
        shareBtn = button("공유", 0xFFE5E7EB, 0xFF111827);
        folderBtn = button("다운로드함", 0xFFE5E7EB, 0xFF111827);
        resultRow.addView(openBtn, weighted());
        resultRow.addView(shareBtn, weighted());
        resultRow.addView(folderBtn, weighted());
        resultBox.addView(resultRow, new LinearLayout.LayoutParams(MATCH, WRAP));
        bottom.addView(resultBox, new LinearLayout.LayoutParams(MATCH, WRAP));

        root.addView(bottom, new LinearLayout.LayoutParams(MATCH, WRAP));
        setContentView(root);

        pickBtn.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_PICK);
        });
        clearBtn.setOnClickListener(v -> {
            for (Item it : items) it.file.delete();
            items.clear();
            resultBox.setVisibility(View.GONE);
            refresh();
        });
        makeBtn.setOnClickListener(v -> createPdf());
        openBtn.setOnClickListener(v -> openPdf());
        shareBtn.setOnClickListener(v -> sharePdf());
        folderBtn.setOnClickListener(v -> openDownloads());
    }

    private class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(final int pos, View convertView, ViewGroup parent) {
            Item it = items.get(pos);

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(8), dp(4), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.WHITE);
            bg.setCornerRadius(dp(10));
            row.setBackground(bg);

            ImageView iv = new ImageView(MainActivity.this);
            iv.setImageBitmap(it.thumb);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.addView(iv, new LinearLayout.LayoutParams(dp(64), dp(64)));

            TextView tv = text((pos + 1) + "번  ·  " + fmtSize(it.size), 15, 0xFF111827, false);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            tlp.leftMargin = dp(12);
            row.addView(tv, tlp);

            row.addView(action("▲", 0xFF374151, v -> move(pos, -1)));
            row.addView(action("▼", 0xFF374151, v -> move(pos, 1)));
            row.addView(action("✕", 0xFFB91C1C, v -> removeAt(pos)));
            return row;
        }
    }

    private void move(int pos, int delta) {
        if (busy) return;
        int j = pos + delta;
        if (j < 0 || j >= items.size()) return;
        Collections.swap(items, pos, j);
        refresh();
    }

    private void removeAt(int pos) {
        if (busy || pos < 0 || pos >= items.size()) return;
        Item it = items.remove(pos);
        it.file.delete();
        refresh();
    }

    private void refresh() {
        adapter.notifyDataSetChanged();
        if (items.isEmpty()) {
            statusView.setText("카톡 등에서 사진을 [공유] → [사진 PDF]로 보내면\n여기에 표시됩니다.");
        } else {
            long sum = 0;
            for (Item it : items) sum += it.size;
            statusView.setText("받은 사진 " + items.size() + "장  ·  " + fmtSize(sum));
        }
        makeBtn.setText(items.isEmpty() ? "PDF 만들기" : "PDF 만들기 (" + items.size() + "장)");
        updateButtons();
    }

    private void setBusy(boolean b) {
        busy = b;
        updateButtons();
    }

    private void updateButtons() {
        enable(pickBtn, !busy);
        enable(clearBtn, !busy && !items.isEmpty());
        enable(makeBtn, !busy && !items.isEmpty());
    }

    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.4f);
    }

    private void showProgress(String s) {
        progressView.setText(s);
        progressView.setVisibility(View.VISIBLE);
    }

    private void hideProgress() {
        progressView.setVisibility(View.GONE);
    }

    private String versionText() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return "v" + pi.versionName + " (빌드 " + pi.getLongVersionCode() + ")";
        } catch (Exception e) {
            return "v?";
        }
    }

    // ───────────────────────── 작은 도구들 ─────────────────────────

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView action(String label, int color, View.OnClickListener l) {
        TextView t = text(label, 18, color, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        t.setOnClickListener(l);
        return t;
    }

    private Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(15);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(dp(10));
        b.setBackground(gd);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    private static String fmtSize(long bytes) {
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.0fKB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1fMB", bytes / 1048576.0);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
