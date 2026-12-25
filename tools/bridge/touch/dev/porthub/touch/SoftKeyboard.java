package dev.porthub.touch;

import android.app.Activity;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

/**
 * The device's soft keyboard for a game that runs outside Android's own text fields: a hidden, transparent EditText
 * inside the activity's own window. Games show it only when the player opens one of their text fields and hide it when
 * that field closes, so playing with the touch controls never brings the keyboard up by itself.
 */
public final class SoftKeyboard {
    public interface Listener {
        /** Text entered or pasted in the field, as UTF-8 characters the game should insert. */
        void text(String text);
        /** Backspace (KeyEvent.KEYCODE_DEL) or Enter (KeyEvent.KEYCODE_ENTER), down and up. */
        void key(int keyCode, boolean down);
        /** The keyboard's Done/Send/Go/Search action was pressed. */
        default void done() { }
        /** The keyboard came up, or went away however it was dismissed. Lets the caller hide the touch controls while writing. */
        default void typing(boolean on) { }
    }

    private final Activity activity;
    private final Listener listener;
    private final InputMethodManager imm;
    private EditText field;
    private boolean active;
    private boolean resetting;
    /** The IME was actually seen on screen for this show(), so its later disappearance means "dismissed". */
    private boolean imeSeen;
    private String last = "";

    public SoftKeyboard(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        imm = (InputMethodManager) activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
    }

    /** Shows the keyboard for a text field, clearing what an earlier field left in the hidden field. */
    public void show() {
        active = true;
        imeSeen = false;
        if (field == null) field = createField();
        reset();
        listener.typing(true);
        field.setVisibility(View.VISIBLE);
        field.requestFocus();
        // Keep the game's surface at its size while the keyboard covers its bottom part.
        try {
            activity.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        } catch (RuntimeException ignored) { }
        field.post(() -> {
            if (!active || field == null) return;
            field.requestFocus();
            imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    public boolean active() { return active; }

    /** Hides the keyboard. */
    public void hide() {
        if (!active && field == null) return;
        boolean was = active;
        active = false;
        imeSeen = false;
        if (field != null) {
            try { imm.hideSoftInputFromWindow(field.getWindowToken(), 0); } catch (RuntimeException ignored) { }
            field.setVisibility(View.GONE);
            field.clearFocus();
            reset();
        }
        if (was) listener.typing(false);
    }

    /** Call when the activity goes away. */
    public void destroy() {
        hide();
        if (field != null) {
            View parent = (View) field.getParent();
            if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(field);
            field = null;
        }
    }

    private void reset() {
        if (field == null) return;
        resetting = true;
        field.setText("");
        resetting = false;
        last = "";
    }

    private void keyTap(int keyCode) {
        listener.key(keyCode, true);
        listener.key(keyCode, false);
    }

    private void enter() {
        keyTap(KeyEvent.KEYCODE_ENTER);
        listener.done();
        hide();
    }

    private TextWatcher watcher() {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (resetting || !active) return;
                String now = s.toString();
                if (now.equals(last)) return;
                // Keep what the field has in common at both ends: the difference is what the player deleted and typed.
                int maxPrefix = Math.min(last.length(), now.length()), prefix = 0;
                while (prefix < maxPrefix && last.charAt(prefix) == now.charAt(prefix)) prefix++;
                int maxSuffix = Math.min(last.length() - prefix, now.length() - prefix), suffix = 0;
                while (suffix < maxSuffix && last.charAt(last.length() - 1 - suffix) == now.charAt(now.length() - 1 - suffix)) suffix++;
                int deleted = last.length() - prefix - suffix;
                String inserted = now.substring(prefix, now.length() - suffix);
                last = now;
                for (int i = 0; i < deleted; i++) keyTap(KeyEvent.KEYCODE_DEL);
                if (!inserted.isEmpty()) listener.text(inserted);
            }
        };
    }

    private EditText createField() {
        EditText f = new EditText(activity) {
            @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                // Back dismisses the keyboard instead of the game: close our side too, so the touch controls come back.
                if (active && keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_DOWN) { hide(); return true; }
                return super.onKeyPreIme(keyCode, event);
            }

            @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
                InputConnection base = super.onCreateInputConnection(outAttrs);
                if (base == null) return null;
                return new InputConnectionWrapper(base, true) {
                    @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                        String was = last;
                        boolean handled = super.deleteSurroundingText(beforeLength, afterLength);
                        if (active && was.equals(last) && beforeLength > 0) {
                            for (int i = 0; i < beforeLength; i++) keyTap(KeyEvent.KEYCODE_DEL);
                        }
                        return handled;
                    }

                    @Override public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
                        String was = last;
                        boolean handled = super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
                        if (active && was.equals(last) && beforeLength > 0) {
                            for (int i = 0; i < beforeLength; i++) keyTap(KeyEvent.KEYCODE_DEL);
                        }
                        return handled;
                    }

                    @Override public boolean sendKeyEvent(KeyEvent event) {
                        int code = event.getKeyCode();
                        if (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL) {
                            if (active) listener.key(KeyEvent.KEYCODE_DEL, event.getAction() == KeyEvent.ACTION_DOWN);
                            return true;
                        }
                        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            if (active && event.getAction() == KeyEvent.ACTION_DOWN) enter();
                            return true;
                        }
                        return super.sendKeyEvent(event);
                    }

                    @Override public boolean performEditorAction(int actionId) {
                        if (actionId != EditorInfo.IME_ACTION_NONE && active) enter();
                        return true;
                    }
                };
            }
        };
        f.setBackgroundColor(Color.TRANSPARENT);
        f.setTextColor(Color.TRANSPARENT);
        f.setCursorVisible(false);
        f.setSingleLine(true);
        f.setPadding(0, 0, 0, 0);
        f.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        f.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
            | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        f.setFocusable(true);
        f.setFocusableInTouchMode(true);
        f.setVisibility(View.GONE);
        f.addTextChangedListener(watcher());
        // Some keyboards dismiss themselves (gesture, its own down-arrow) without telling the editor. Watch the
        // IME insets: once it had been up and is gone, treat that as hide() so listeners don't stay in "typing".
        if (android.os.Build.VERSION.SDK_INT >= 30) f.setOnApplyWindowInsetsListener((v, insets) -> {
            int ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            if (active && ime > 0) imeSeen = true;
            else if (active && imeSeen && ime == 0) hide();
            return insets;
        });
        ViewGroup root = (ViewGroup) activity.getWindow().getDecorView();
        root.addView(f, new ViewGroup.LayoutParams(1, 1));
        return f;
    }
}
