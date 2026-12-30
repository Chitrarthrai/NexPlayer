package neel.nex.player;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.EditText;

/** Typing-page field that reports pure cursor moves (AF):
 *  TextWatcher only sees text changes, so a tap that only
 *  moves the phone cursor never reached the TV. */
final class RemoteKeyboardEditText extends EditText {

    interface SelectionListener {
        void onSelection(int selStart, int selEnd);
    }

    private SelectionListener selectionListener;

    RemoteKeyboardEditText(Context ctx) { super(ctx); }

    RemoteKeyboardEditText(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
    }

    RemoteKeyboardEditText(Context ctx, AttributeSet attrs,
                           int defStyleAttr) {
        super(ctx, attrs, defStyleAttr);
    }

    void setSelectionListener(SelectionListener listener) {
        selectionListener = listener;
    }

    @Override protected void onSelectionChanged(int selStart,
                                                int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        SelectionListener listener = selectionListener;
        if (listener != null) {
            listener.onSelection(selStart, selEnd);
        }
    }
}
