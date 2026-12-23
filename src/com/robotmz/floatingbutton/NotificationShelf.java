package com.robotmz.floatingbutton;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Renders all Web app notices in the host's single foreground notification. */
final class NotificationShelf {
    static final String ACTION_CONTROL = "com.robotmz.floatingbutton.action.CONTROL_NOTIFICATIONS";
    private static final String EXTRA_COMMAND = "command";
    private static final String EXTRA_KEY = "key";
    private static final String EXTRA_PAGE = "page";
    private static final String OPEN = "open";
    private static final String CLOSE = "close";
    private static final String LIST = "list";
    private static final String DETAIL = "detail";
    private static final String LIST_PAGE = "list_page";
    private static final String DETAIL_PAGE = "detail_page";
    private static final int ROWS_PER_PAGE = 2;
    private static final int TEXT_PAGE_SIZE = 144;
    private static final String TITLE = "Web 应用通知";

    private final Context context;
    private final String channelId;
    private final Consumer<Notification> publish;
    private List<NotificationBridge.Entry> entries = new ArrayList<>();
    private boolean opened;
    private String selectedKey;
    private int appCount;
    private int listPage;
    private int detailPage;

    NotificationShelf(Context context, String channelId, Consumer<Notification> publish) {
        this.context = context;
        this.channelId = channelId;
        this.publish = publish;
    }

    void update(List<NotificationBridge.Entry> updated) {
        int previousSize = entries.size();
        int previousAppCount = appCount;
        NotificationBridge.Entry previouslySelected = select(selectedKey);
        entries = new ArrayList<>(updated);
        Set<String> apps = new HashSet<>();
        for (NotificationBridge.Entry entry : entries) apps.add(entry.appId);
        appCount = apps.size();
        if (entries.isEmpty()) {
            reset();
            if (previousSize != 0) publish.accept(null);
            return;
        }
        if (!opened && previousSize == entries.size() && previousAppCount == appCount) return;
        listPage = clampPage(listPage, listPageCount());
        NotificationBridge.Entry selection = select(selectedKey);
        if (selection == null) selectedKey = null;
        else if (selection == previouslySelected && previousSize == entries.size()
                && previousAppCount == appCount) return;
        render();
    }

    void handle(Intent intent) {
        if (entries.isEmpty()) return;
        String command = intent.getStringExtra(EXTRA_COMMAND);
        if (command == null) return;
        String key = intent.getStringExtra(EXTRA_KEY);
        int page = intent.getIntExtra(EXTRA_PAGE, 0);
        switch (command) {
            case OPEN:
                opened = true;
                break;
            case CLOSE:
                reset();
                break;
            case LIST:
                if (!opened) return;
                selectedKey = null;
                break;
            case DETAIL:
                if (!opened || select(key) == null) return;
                selectedKey = key;
                detailPage = 0;
                break;
            case LIST_PAGE:
                if (!opened || selectedKey != null) return;
                listPage = clampPage(page, listPageCount());
                break;
            case DETAIL_PAGE:
                if (!opened || key == null || !key.equals(selectedKey)) return;
                detailPage = page;
                break;
            default:
                return;
        }
        render();
    }

    private void reset() {
        opened = false;
        selectedKey = null;
        listPage = 0;
        detailPage = 0;
    }

    private NotificationBridge.Entry select(String key) {
        if (key == null) return null;
        for (NotificationBridge.Entry entry : entries) {
            if (key.equals(entry.key)) return entry;
        }
        return null;
    }

    private void render() {
        NotificationBridge.Entry selected = opened ? select(selectedKey) : null;
        String count = appCount + " 个应用 · " + entries.size() + " 条通知";
        String heading = selected != null ? selected.appName
                : opened ? TITLE : TITLE + " · " + appCount + " 个应用";
        PendingIntent toggle = action(opened ? CLOSE : OPEN, null, 0);
        RemoteViews compact = header(R.layout.notification_shelf, heading, selected, toggle);
        RemoteViews expanded = header(R.layout.notification_shelf_expanded, heading, selected, toggle);
        if (opened) {
            addQuickRow(compact, selected);
            if (selected == null) addOverview(expanded);
            else addDetail(expanded, selected);
        }

        Notification.Builder builder = new Notification.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(TITLE)
                .setContentText(count)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(compact)
                .setCustomBigContentView(expanded);
        if (!opened) builder.setContentIntent(toggle);
        publish.accept(builder.build());
    }

    private RemoteViews header(int layout, String heading, NotificationBridge.Entry selected,
            PendingIntent toggle) {
        RemoteViews views = remote(layout);
        views.setTextViewText(R.id.notification_shelf_title, heading);
        views.setTextViewText(R.id.notification_shelf_toggle, opened ? "全部收起" : "展开");
        views.setOnClickPendingIntent(R.id.notification_shelf_toggle, toggle);
        views.setViewVisibility(R.id.notification_shelf_back, selected == null ? View.GONE : View.VISIBLE);
        if (selected != null) {
            views.setTextViewText(R.id.notification_shelf_back, "收起");
            views.setOnClickPendingIntent(R.id.notification_shelf_back, action(LIST, null, 0));
        }
        views.removeAllViews(R.id.notification_shelf_body);
        views.setViewVisibility(R.id.notification_shelf_body, opened ? View.VISIBLE : View.GONE);
        return views;
    }

    private void addQuickRow(RemoteViews views, NotificationBridge.Entry selected) {
        RemoteViews row = remote(R.layout.notification_shelf_quick_row);
        if (selected != null) {
            String summary = oneLine(selected.summary);
            row.setTextViewText(R.id.notification_shelf_quick_first,
                    summary.isEmpty() ? oneLine(selected.title) : summary);
        } else {
            int start = listPage * ROWS_PER_PAGE;
            bindQuickEntry(row, R.id.notification_shelf_quick_first, entries.get(start));
            if (start + 1 < entries.size()) {
                bindQuickEntry(row, R.id.notification_shelf_quick_second, entries.get(start + 1));
            }
            int count = listPageCount();
            if (count > 1) {
                int next = (listPage + 1) % count;
                row.setViewVisibility(R.id.notification_shelf_quick_next, View.VISIBLE);
                row.setTextViewText(R.id.notification_shelf_quick_next, (listPage + 1) + "/" + count + " ›");
                row.setContentDescription(R.id.notification_shelf_quick_next, "下一页应用通知");
                row.setOnClickPendingIntent(R.id.notification_shelf_quick_next, action(LIST_PAGE, null, next));
            }
        }
        views.addView(R.id.notification_shelf_body, row);
    }

    private void bindQuickEntry(RemoteViews row, int id, NotificationBridge.Entry entry) {
        String title = oneLine(entry.title);
        String name = title.equals(entry.appName) ? entry.appName : entry.appName + " · " + title;
        row.setViewVisibility(id, View.VISIBLE);
        row.setTextViewText(id, name + " ›");
        row.setContentDescription(id, "展开" + name);
        row.setOnClickPendingIntent(id, action(DETAIL, entry.key, 0));
    }

    private void addOverview(RemoteViews views) {
        int start = listPage * ROWS_PER_PAGE;
        int end = Math.min(entries.size(), start + ROWS_PER_PAGE);
        for (int i = start; i < end; i++) {
            NotificationBridge.Entry entry = entries.get(i);
            RemoteViews row = remote(R.layout.notification_shelf_row);
            String title = oneLine(entry.title);
            String text = title.equals(entry.appName) ? title : entry.appName + " · " + title;
            String summary = oneLine(entry.summary);
            if (!summary.isEmpty() && !summary.equals(title)) text += " · " + summary;
            row.setTextViewText(R.id.notification_shelf_row_text, text);
            PendingIntent open = action(DETAIL, entry.key, 0);
            row.setOnClickPendingIntent(R.id.notification_shelf_row_text, open);
            row.setOnClickPendingIntent(R.id.notification_shelf_row_open, open);
            views.addView(R.id.notification_shelf_body, row);
        }
        addPager(views, LIST_PAGE, null, listPage, listPageCount());
    }

    private void addDetail(RemoteViews views, NotificationBridge.Entry selected) {
        RemoteViews detail = selected.createDetail();
        if (detail.getLayoutId() == R.layout.notification_host_text_detail) {
            List<String> pages = textPages(selected.detailText());
            detailPage = clampPage(detailPage, pages.size());
            detail.setTextViewText(R.id.notification_host_text, pages.get(detailPage));
            views.addView(R.id.notification_shelf_body, detail);
            addPager(views, DETAIL_PAGE, selected.key, detailPage, pages.size());
            return;
        }
        views.addView(R.id.notification_shelf_body, detail);
    }

    private void addPager(RemoteViews views, String command, String key, int page, int count) {
        if (count <= 1) return;
        RemoteViews pager = remote(R.layout.notification_shelf_pager);
        pager.setTextViewText(R.id.notification_shelf_page, (page + 1) + " / " + count);
        bindPageButton(pager, R.id.notification_shelf_prev, command, key, page - 1, page > 0);
        bindPageButton(pager, R.id.notification_shelf_next, command, key, page + 1, page + 1 < count);
        views.addView(R.id.notification_shelf_body, pager);
    }

    private void bindPageButton(RemoteViews pager, int id, String command, String key, int page,
            boolean available) {
        pager.setViewVisibility(id, available ? View.VISIBLE : View.INVISIBLE);
        if (available) pager.setOnClickPendingIntent(id, action(command, key, page));
    }

    private PendingIntent action(String command, String key, int page) {
        Uri identity = new Uri.Builder().scheme("floating-notification").authority("shelf")
                .appendPath(command).appendPath(key == null ? "" : key)
                .appendQueryParameter("page", Integer.toString(page)).build();
        Intent intent = new Intent(context, FloatingService.class)
                .setAction(ACTION_CONTROL)
                .setData(identity)
                .putExtra(EXTRA_COMMAND, command)
                .putExtra(EXTRA_KEY, key)
                .putExtra(EXTRA_PAGE, page);
        return PendingIntent.getService(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private RemoteViews remote(int layout) {
        return new RemoteViews(context.getPackageName(), layout);
    }

    private int listPageCount() {
        return (entries.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE;
    }

    private static int clampPage(int page, int count) {
        return Math.max(0, Math.min(page, count - 1));
    }

    private static String oneLine(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    private static List<String> textPages(String text) {
        List<String> pages = new ArrayList<>();
        for (int start = 0; start < text.length();) {
            int end = Math.min(text.length(), start + TEXT_PAGE_SIZE);
            int newlines = 0;
            for (int i = start; i < end; i++) {
                if (text.charAt(i) == '\n' && ++newlines == 6) {
                    end = i + 1;
                    break;
                }
            }
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            pages.add(text.substring(start, end));
            start = end;
        }
        if (pages.isEmpty()) pages.add("");
        return pages;
    }
}
