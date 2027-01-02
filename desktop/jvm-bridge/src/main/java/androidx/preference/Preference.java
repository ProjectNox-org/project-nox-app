package androidx.preference;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class Preference {
    private final Context context;
    private String key;
    private CharSequence title;
    private CharSequence summary;
    private Object defaultValue;
    private boolean enabled = true;
    private boolean visible = true;
    private boolean persistent = true;
    private int order = 0;
    private CharSequence dialogTitle;
    private CharSequence dialogMessage;
    private OnPreferenceChangeListener changeListener;

    public Preference(Context context) { this.context = context; }
    public Context getContext() { return context; }
    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }
    public CharSequence getTitle() { return title; }
    public void setTitle(CharSequence title) { this.title = title; }
    public CharSequence getSummary() { return summary; }
    public void setSummary(CharSequence summary) { this.summary = summary; }
    public void setDefaultValue(Object defaultValue) { this.defaultValue = defaultValue; }
    public Object getDefaultValue() { return defaultValue; }
    public void setOnPreferenceChangeListener(OnPreferenceChangeListener l) { this.changeListener = l; }
    public OnPreferenceChangeListener getOnPreferenceChangeListener() { return changeListener; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isVisible() { return visible; }
    public void setVisible(boolean visible) { this.visible = visible; }
    public boolean isPersistent() { return persistent; }
    public void setPersistent(boolean persistent) { this.persistent = persistent; }
    public int getOrder() { return order; }
    public void setOrder(int order) { this.order = order; }
    public CharSequence getDialogTitle() { return dialogTitle; }
    public void setDialogTitle(CharSequence title) { this.dialogTitle = title; }
    public CharSequence getDialogMessage() { return dialogMessage; }
    public void setDialogMessage(CharSequence msg) { this.dialogMessage = msg; }
    public void setSummaryProvider(Object provider) {}

    public interface OnPreferenceChangeListener {
        boolean onPreferenceChange(Preference preference, Object newValue);
    }

    public interface OnPreferenceClickListener {
        boolean onPreferenceClick(Preference preference);
    }
    private OnPreferenceClickListener clickListener;
    public void setOnPreferenceClickListener(OnPreferenceClickListener l) { this.clickListener = l; }
    public OnPreferenceClickListener getOnPreferenceClickListener() { return clickListener; }
    public void setSingleLineTitle(boolean singleLineTitle) {}
    public void setIconSpaceReserved(boolean iconSpaceReserved) {}
    public void setSelectable(boolean selectable) {}
}
