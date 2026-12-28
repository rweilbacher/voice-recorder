package dev.roland.recorder;

import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.util.Log;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.TextView;

/** A stand-in keyboard that logs when it opens and which text is selected at that moment. */
public class TestKeyboard extends InputMethodService {
    @Override
    public View onCreateInputView() {
        TextView view = new TextView(this);
        view.setText("Test keyboard");
        view.setHeight(700);
        view.setBackgroundColor(Color.GRAY);
        return view;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public boolean onEvaluateInputViewShown() {
        super.onEvaluateInputViewShown();
        return true;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        InputConnection input = getCurrentInputConnection();
        Log.i("TestKeyboard", "Opened, selected: '" + (input == null ? null : input.getSelectedText(0)) + "'");
    }
}
