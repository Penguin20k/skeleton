package com.example.skeleton.features;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.skeleton.Main;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatAvatarContainer;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Версии сообщения в виде чата: шапка, обои, пузыри снизу. */
public final class HistoryScreen extends BaseFragment {
    static final class Version {
        final String text;
        final long time;

        Version(String text, long time) {
            this.text = text;
            this.time = time;
        }
    }

    private final List<Version> versions;
    private final boolean out;
    private final TLRPC.User user;
    private final TLRPC.Chat chat;

    HistoryScreen(List<Version> versions, boolean out, TLRPC.User user, TLRPC.Chat chat) {
        this.versions = versions;
        this.out = out;
        this.user = user;
        this.chat = chat;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        header(context);

        FrameLayout root = new Wallpaper(context);

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setGravity(Gravity.BOTTOM);
        int pad = AndroidUtilities.dp(8);
        list.setPadding(pad, pad, pad, pad);
        for (Version version : versions) list.addView(bubble(context, version), params());

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(list);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        fragmentView = root;
        return root;
    }

    /** Обои на весь экран с обрезкой по центру. */
    private static final class Wallpaper extends FrameLayout {
        private final Drawable image = Theme.getCachedWallpaper();

        Wallpaper(Context context) {
            super(context);
            setWillNotDraw(false);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (image == null) return;
            int width = image.getIntrinsicWidth();
            int height = image.getIntrinsicHeight();
            if (width <= 0 || height <= 0) {
                image.setBounds(0, 0, getWidth(), getHeight());
            } else {
                float scale = Math.max(getWidth() / (float) width, getHeight() / (float) height);
                int w = (int) Math.ceil(width * scale);
                int h = (int) Math.ceil(height * scale);
                int x = (getWidth() - w) / 2;
                int y = (getHeight() - h) / 2;
                image.setBounds(x, y, x + w, y + h);
            }
            image.draw(canvas);
        }
    }

    private void header(Context context) {
        String name = chat != null ? chat.title : user != null ? user.first_name : "Сообщение";
        try {
            ChatAvatarContainer title = new ChatAvatarContainer(context, null, false);
            title.setTitle(name);
            title.setSubtitle("версии правок: " + (versions.size() - 1));
            if (chat != null) title.setChatAvatar(chat);
            else if (user != null) title.setUserAvatar(user);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -1);
            params.leftMargin = AndroidUtilities.dp(56);
            actionBar.addView(title, params);
        } catch (Throwable t) {
            Main.log("history header", t);
            actionBar.setTitle(name);
        }
    }

    private LinearLayout.LayoutParams params() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.gravity = out ? Gravity.RIGHT : Gravity.LEFT;
        params.topMargin = AndroidUtilities.dp(6);
        return params;
    }

    private View bubble(Context context, Version version) {
        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Theme.getColor(out ? Theme.key_chat_outBubble : Theme.key_chat_inBubble));
        shape.setCornerRadius(AndroidUtilities.dp(16));
        bubble.setBackground(shape);
        int side = AndroidUtilities.dp(12);
        bubble.setPadding(side, AndroidUtilities.dp(7), side, AndroidUtilities.dp(6));

        TextView text = new TextView(context);
        text.setText(version.text.isEmpty() ? "(без текста)" : version.text);
        text.setTextSize(16);
        text.setMaxWidth(AndroidUtilities.dp(280));
        text.setTextIsSelectable(true);
        text.setTextColor(Theme.getColor(out ? Theme.key_chat_messageTextOut : Theme.key_chat_messageTextIn));
        bubble.addView(text);

        TextView time = new TextView(context);
        time.setText(new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(version.time)));
        time.setTextSize(11);
        time.setTextColor(Theme.getColor(out ? Theme.key_chat_outTimeText : Theme.key_chat_inTimeText));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(-2, -2);
        right.gravity = Gravity.RIGHT;
        bubble.addView(time, right);
        return bubble;
    }
}
