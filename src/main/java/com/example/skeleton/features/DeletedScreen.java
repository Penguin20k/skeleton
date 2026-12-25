package com.example.skeleton.features;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.skeleton.Main;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Удалённые сообщения из всех чатов в одной ленте. */
public final class DeletedScreen extends BaseFragment {
    static final class Item {
        final long dialog;
        final TLRPC.Message message;

        Item(long dialog, TLRPC.Message message) {
            this.dialog = dialog;
            this.message = message;
        }
    }

    private final int account;
    private final List<Item> items;
    private LinearLayout list;
    /** Номер сворачивания приложения, на котором открыли закрытые чаты. */
    private int revealed = -1;
    private final Set<Long> opened = new HashSet<>();

    DeletedScreen(int account, List<Item> items) {
        this.account = account;
        this.items = items;
    }

    @Override
    public View createView(Context context) {
        try {
            return build(context);
        } catch (Throwable t) {
            Main.log("deleted screen", t);
            TextView error = new TextView(context);
            error.setText("Не удалось открыть список:\n" + android.util.Log.getStackTraceString(t));
            error.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            error.setTextIsSelectable(true);
            ScrollView scroll = new ScrollView(context);
            scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            scroll.addView(error);
            fragmentView = scroll;
            return scroll;
        }
    }

    private View build(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle("Удалённые сообщения");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        FrameLayout root = new HistoryScreen.Wallpaper(context);
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setGravity(Gravity.BOTTOM);
        int pad = AndroidUtilities.dp(8);
        list.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(list);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        fill(context);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        fragmentView = root;
        return root;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (list != null) fill(list.getContext());
    }

    private void fill(Context context) {
        list.removeAllViews();
        int hidden = 0;
        for (Item item : items) {
            if (ChatLock.isLocked(account, item.dialog)
                    && (revealed != ChatLock.stops || !opened.contains(item.dialog))) {
                hidden++;
                continue;
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.topMargin = AndroidUtilities.dp(6);
            try {
                list.addView(bubble(context, item), params);
            } catch (Throwable t) {
                Main.log("deleted item", t);
            }
        }
        if (hidden > 0) {
            TextView button = text(context, "🔒 Показать закрытые (" + hidden + ")", 15);
            background(button);
            button.setOnClickListener(v -> ChatLock.reveal(context, account, chats -> {
                if (revealed != ChatLock.stops) opened.clear();
                revealed = ChatLock.stops;
                opened.addAll(chats);
                fill(context);
            }));
            list.addView(button, 0);
        } else if (items.isEmpty()) {
            TextView empty = text(context, "Пока ничего нет", 15);
            background(empty);
            list.addView(empty);
        }
    }

    private static TextView text(Context context, CharSequence value, int size) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setMaxWidth(AndroidUtilities.dp(300));
        view.setTextColor(Theme.getColor(Theme.key_chat_messageTextIn));
        return view;
    }

    private static void background(View view) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Theme.getColor(Theme.key_chat_inBubble));
        shape.setCornerRadius(AndroidUtilities.dp(16));
        view.setBackground(shape);
        int side = AndroidUtilities.dp(12);
        view.setPadding(side, AndroidUtilities.dp(8), side, AndroidUtilities.dp(8));
    }

    private View bubble(Context context, Item item) {
        MessagesController controller = MessagesController.getInstance(account);
        TLRPC.Message message = item.message;
        String chat = name(controller, item.dialog);
        long from = message.from_id == null ? item.dialog
                : message.from_id.user_id != 0 ? message.from_id.user_id
                : -(message.from_id.chat_id != 0 ? message.from_id.chat_id : message.from_id.channel_id);
        String sender = message.out ? "Вы" : name(controller, from);

        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        background(bubble);
        TextView title = text(context, sender.equals(chat) ? chat : chat + " · " + sender, 13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bubble.addView(title);
        String body = message.message == null ? "" : message.message;
        if (message.media instanceof TLRPC.TL_messageMediaPhoto) body = "📷 Фото\n" + body;
        else if (message.media instanceof TLRPC.TL_messageMediaDocument) body = "📎 Вложение\n" + body;
        bubble.addView(text(context, body.trim().isEmpty() ? "(без текста)" : body.trim(), 16));
        TextView time = text(context, new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                .format(new Date(message.date * 1000L)), 11);
        time.setTextColor(Theme.getColor(Theme.key_chat_inTimeText));
        bubble.addView(time);
        bubble.setOnClickListener(v -> open(item));
        return bubble;
    }

    private static String name(MessagesController controller, long id) {
        if (id > 0) {
            TLRPC.User user = controller.getUser(id);
            if (user != null && user.first_name != null) return user.first_name;
            if (user != null) return "Удалённый аккаунт";
        } else {
            TLRPC.Chat chat = controller.getChat(-id);
            if (chat != null && chat.title != null) return chat.title;
        }
        return String.valueOf(id);
    }

    private void open(Item item) {
        if (DialogObject.isEncryptedDialog(item.dialog)) return;
        Bundle args = new Bundle();
        if (item.dialog > 0) args.putLong("user_id", item.dialog);
        else args.putLong("chat_id", -item.dialog);
        args.putInt("message_id", item.message.id);
        presentFragment(new ChatActivity(args));
    }
}
