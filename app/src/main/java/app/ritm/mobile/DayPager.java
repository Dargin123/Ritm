package app.ritm.mobile;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

final class DayPager extends FrameLayout {
    private enum Direction { UNDECIDED, VERTICAL, HORIZONTAL }

    private final IntFunction<ScrollView> createPage;
    private final IntConsumer selectOffset;
    private final ScrollView[] pages = new ScrollView[3];
    private final int touchSlop;
    private final float density;
    private final GradientDrawable nextEdge = new GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0x78000000, 0x00000000});
    private final GradientDrawable previousEdge = new GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT, new int[]{0x78000000, 0x00000000});
    private Direction direction = Direction.UNDECIDED;
    private VelocityTracker velocity;
    private int pointer = -1;
    private float fromX;
    private float fromY;
    private float drag;
    private ValueAnimator settle;
    private Runnable pendingRefresh;
    private boolean ignoreTouch;

    DayPager(Context context, IntFunction<ScrollView> createPage, IntConsumer selectOffset) {
        super(context);
        this.createPage = createPage;
        this.selectOffset = selectOffset;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        density = getResources().getDisplayMetrics().density;
    }

    boolean deferRefresh(Runnable refresh) {
        if (direction != Direction.HORIZONTAL && settle == null) return false;
        pendingRefresh = refresh;
        return true;
    }

    void reset(boolean preserveScroll) {
        int scrollY = preserveScroll && pages[1] != null ? pages[1].getScrollY() : 0;
        removeAllViews();
        for (int index = 0; index < pages.length; index++) pages[index] = addPage(index);
        placePages(0);
        ScrollView current = pages[1];
        if (scrollY != 0) current.post(() -> current.scrollTo(0, scrollY));
    }

    void step(int offset) {
        if (settle == null && direction != Direction.HORIZONTAL && pages[1] != null) animateTo(offset);
    }

    private ScrollView addPage(int index) {
        ScrollView page = createPage.apply(index - 1);
        addView(page, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setActive(page, index == 1);
        return page;
    }

    private static void setActive(ScrollView page, boolean active) {
        page.setImportantForAccessibility(active
                ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        page.setDescendantFocusability(active ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
        page.setFocusable(active);
    }

    private void placePages(float offset) {
        drag = offset;
        for (int index = 0; index < pages.length; index++) {
            if (pages[index] != null) pages[index].setTranslationX((index - 1) * getWidth() + offset);
        }
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (settle == null && direction != Direction.HORIZONTAL) placePages(0);
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (drag == 0) return;
        int seam = Math.round(drag < 0 ? getWidth() + drag : drag);
        int edgeWidth = Math.round(14 * density);
        GradientDrawable edge = drag < 0 ? nextEdge : previousEdge;
        edge.setBounds(drag < 0 ? seam : seam - edgeWidth, 0, drag < 0 ? seam + edgeWidth : seam, getHeight());
        edge.draw(canvas);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) ignoreTouch = false;
        if (settle != null) ignoreTouch = true;
        if (ignoreTouch) return true;
        if (action == MotionEvent.ACTION_DOWN) beginGesture(event);
        if (velocity != null) velocity.addMovement(event);
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (direction == Direction.HORIZONTAL) {
                finishGesture(0);
                ignoreTouch = true;
                return true;
            }
            direction = Direction.VERTICAL;
        }
        if (action == MotionEvent.ACTION_MOVE && direction != Direction.VERTICAL) {
            int index = event.findPointerIndex(pointer);
            if (index >= 0) {
                float x = event.getX(index) - fromX;
                float y = event.getY(index) - fromY;
                if (direction == Direction.UNDECIDED
                        && Math.abs(x) > touchSlop && Math.abs(x) > Math.abs(y) * 1.35f) {
                    direction = Direction.HORIZONTAL;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else if (direction == Direction.UNDECIDED && Math.abs(y) > touchSlop) {
                    direction = Direction.VERTICAL;
                }
                if (direction == Direction.HORIZONTAL) {
                    placePages(Math.max(-getWidth(), Math.min(getWidth(), x)));
                    return true;
                }
            }
        }
        if (direction == Direction.HORIZONTAL) {
            if (action == MotionEvent.ACTION_UP) {
                velocity.computeCurrentVelocity(1000);
                float speed = velocity.getXVelocity(pointer);
                boolean far = Math.abs(drag) >= getWidth() * 0.25f;
                boolean fast = Math.abs(drag) >= 24 * density && Math.abs(speed) >= 650 * density
                        && Math.signum(speed) == Math.signum(drag);
                finishGesture(far || fast ? (drag < 0 ? 1 : -1) : 0);
            } else if (action == MotionEvent.ACTION_CANCEL) {
                finishGesture(0);
            }
            return true;
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) clearGesture();
        return handled || action == MotionEvent.ACTION_DOWN;
    }

    private void beginGesture(MotionEvent event) {
        clearGesture();
        velocity = VelocityTracker.obtain();
        pointer = event.getPointerId(0);
        fromX = event.getX();
        fromY = event.getY();
        WindowInsets insets = getRootWindowInsets();
        Insets gestures = insets == null ? Insets.NONE : insets.getInsets(WindowInsets.Type.systemGestures());
        if (fromX < Math.max(12 * density, gestures.left)
                || fromX > getWidth() - Math.max(12 * density, gestures.right)) {
            direction = Direction.VERTICAL;
        }
    }

    private void finishGesture(int offset) {
        clearGesture();
        getParent().requestDisallowInterceptTouchEvent(false);
        animateTo(offset);
    }

    private void clearGesture() {
        if (velocity != null) velocity.recycle();
        velocity = null;
        pointer = -1;
        direction = Direction.UNDECIDED;
    }

    private void animateTo(int offset) {
        float target = -offset * getWidth();
        if (!ValueAnimator.areAnimatorsEnabled() || getWidth() == 0 || drag == target) {
            completeTransition(offset);
            return;
        }
        settle = ValueAnimator.ofFloat(drag, target);
        settle.setDuration(100 + Math.round(125 * Math.abs(target - drag) / getWidth()));
        settle.setInterpolator(new DecelerateInterpolator());
        settle.addUpdateListener(animation -> placePages((float) animation.getAnimatedValue()));
        settle.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                settle = null;
                completeTransition(offset);
            }
        });
        settle.start();
    }

    private void completeTransition(int offset) {
        if (offset > 0) {
            removeView(pages[0]);
            pages[0] = pages[1];
            pages[1] = pages[2];
            pages[2] = null;
        } else if (offset < 0) {
            removeView(pages[2]);
            pages[2] = pages[1];
            pages[1] = pages[0];
            pages[0] = null;
        }
        placePages(0);
        if (offset != 0) {
            selectOffset.accept(offset);
            setActive(pages[1 - offset], false);
            setActive(pages[1], true);
        }
        if (pendingRefresh != null) {
            Runnable refresh = pendingRefresh;
            pendingRefresh = null;
            refresh.run();
        } else if (offset != 0) {
            pages[1 + offset] = addPage(1 + offset);
            placePages(0);
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (settle != null) {
            settle.removeAllListeners();
            settle.cancel();
            settle = null;
        }
        pendingRefresh = null;
        clearGesture();
        super.onDetachedFromWindow();
    }
}
