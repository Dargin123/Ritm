package app.ritm.mobile;

import android.content.Context;
import android.graphics.Insets;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.ScrollView;

import java.util.function.IntConsumer;

final class DayScrollView extends ScrollView {
    private enum Direction { UNDECIDED, VERTICAL, HORIZONTAL }

    private final IntConsumer selectOffset;
    private final int touchSlop;
    private final float density;
    private int pointer = -1;
    private float fromX;
    private float fromY;
    private Direction direction = Direction.UNDECIDED;

    DayScrollView(Context context, IntConsumer selectOffset) {
        super(context);
        this.selectOffset = selectOffset;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        density = getResources().getDisplayMetrics().density;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointer = event.getPointerId(0);
            fromX = event.getX();
            fromY = event.getY();
            WindowInsets insets = getRootWindowInsets();
            Insets gestures = insets == null ? Insets.NONE : insets.getInsets(WindowInsets.Type.systemGestures());
            direction = fromX < Math.max(12 * density, gestures.left)
                    || fromX > getWidth() - Math.max(12 * density, gestures.right)
                    ? Direction.VERTICAL : Direction.UNDECIDED;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (direction == Direction.HORIZONTAL) {
                pointer = -1;
                return true;
            }
            direction = Direction.VERTICAL;
        } else if (action == MotionEvent.ACTION_MOVE && direction == Direction.UNDECIDED) {
            int index = event.findPointerIndex(pointer);
            if (index >= 0) {
                float horizontal = Math.abs(event.getX(index) - fromX);
                float vertical = Math.abs(event.getY(index) - fromY);
                if (horizontal > touchSlop && horizontal > vertical * 1.4f) {
                    direction = Direction.HORIZONTAL;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    return true;
                }
                if (vertical > touchSlop && vertical >= horizontal / 1.4f) direction = Direction.VERTICAL;
            }
        }
        if (direction != Direction.HORIZONTAL) return super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP) {
            float delta = event.getX() - fromX;
            float threshold = Math.max(48 * density, Math.min(80 * density, getWidth() * 0.17f));
            if (pointer >= 0 && Math.abs(delta) >= threshold) selectOffset.accept(delta < 0 ? 1 : -1);
        }
        return true;
    }
}
