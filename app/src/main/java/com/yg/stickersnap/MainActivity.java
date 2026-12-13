package com.yg.stickersnap;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 入口页：三个开关 + 一个状态面板。
 *
 * 顺序很重要：
 *   ① 悬浮窗权限
 *   ② 屏幕捕获授权（MediaProjection）→ 立刻拉起 CaptureService
 *   ③ 无障碍（可选，精准模式才需要）
 *   ④ 启动悬浮球
 */
public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 1001;

    private TextView status;
    private Button btnOverlay, btnCapture, btnA11y, btnBall;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildUi());
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    // ------------------------------------------------------------ UI

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(32), dp(20), dp(32));
        root.setBackgroundColor(0xFF121216);
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("取表情");
        title.setTextSize(26);
        title.setTextColor(Color.WHITE);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("刷抖音时，点悬浮球就能把画面上的表情存进相册");
        sub.setTextSize(13);
        sub.setTextColor(0xFF8A8A96);
        sub.setPadding(0, dp(6), 0, dp(24));
        root.addView(sub);

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(0xFF4CE0B3);
        status.setPadding(dp(14), dp(14), dp(14), dp(14));
        status.setBackgroundColor(0xFF1C1C22);
        root.addView(status);

        btnOverlay = makeBtn("① 允许悬浮窗", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            }
        });
        root.addView(btnOverlay);

        btnCapture = makeBtn("② 授权屏幕捕获", new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestProjection();
            }
        });
        root.addView(btnCapture);

        btnA11y = makeBtn("③ 打开无障碍（可选·精准模式）", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        root.addView(btnA11y);

        btnBall = makeBtn("④ 启动悬浮球", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (CaptureBridge.projection == null) {
                    toast("先完成第 ② 步");
                    return;
                }
                startService(new Intent(MainActivity.this, FloatBallService.class));
                toast("悬浮球已启动");
                moveTaskToBack(true);
            }
        });
        root.addView(btnBall);

        TextView help = new TextView(this);
        help.setText("\n用法：\n"
                + "· 单击悬浮球 → 存当前这一帧（静态表情/画面）\n"
                + "· 长按悬浮球 → 松手时取「按下前 3 秒」，自动判断静动，动态出 GIF\n"
                + "· 双击悬浮球 → 调选区（框住表情所在的区域），再双击保存\n"
                + "· 悬浮球可以随便拖，会自动吸附到屏幕边缘\n\n"
                + "文件都放在相册的「取表情」文件夹里。");
        help.setTextSize(12);
        help.setTextColor(0xFF8A8A96);
        help.setPadding(0, dp(24), 0, 0);
        root.addView(help);

        return sv;
    }

    private Button makeBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------ 授权

    private void requestProjection() {
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PROJECTION) return;
        if (res != RESULT_OK || data == null) {
            toast("授权被取消");
            return;
        }
        Intent i = new Intent(this, CaptureService.class);
        i.putExtra(CaptureService.EXTRA_RESULT_CODE, res);
        i.putExtra(CaptureService.EXTRA_DATA, data);
        startForegroundService(i);
        toast("采集中，去抖音点悬浮球吧");
        refresh();
    }

    // ------------------------------------------------------------ 状态

    private void refresh() {
        StringBuilder sb = new StringBuilder();
        sb.append(Settings.canDrawOverlays(this) ? "✓ 悬浮窗\n" : "✗ 悬浮窗未授权\n");
        sb.append(CaptureBridge.projection != null ? "✓ 屏幕捕获已授权\n" : "✗ 屏幕捕获未授权\n");
        sb.append(isA11yOn() ? "✓ 无障碍已开\n" : "· 无障碍未开（可选）\n");
        sb.append(CaptureBridge.running
                ? "● 正在采帧  平均间隔 " + String.format("%.0f", CaptureBridge.avgIntervalMs()) + " ms"
                : "○ 未在采帧");
        status.setText(sb.toString());

        if (btnBall != null) {
            btnBall.setEnabled(CaptureBridge.projection != null);
        }
    }

    private boolean isA11yOn() {
        String s = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return !TextUtils.isEmpty(s) && s.contains(getPackageName());
    }

    // ------------------------------------------------------------ 小工具

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
