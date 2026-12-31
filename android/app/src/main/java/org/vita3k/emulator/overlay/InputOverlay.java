/*
 * Copyright 2013 Dolphin Emulator Project
 * SPDX-License-Identifier: GPL-2.0-or-later
 */

package org.vita3k.emulator.overlay;

import org.vita3k.emulator.R;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.View.OnTouchListener;

import java.util.HashSet;
import java.util.Set;

/**
 * Draws the interactive input overlay on top of the
 * {@link SurfaceView} that is rendering emulation.
 */
public final class InputOverlay extends SurfaceView implements OnTouchListener
{
  // mirror what is in controller_dialog.cpp
  public final static int OVERLAY_MASK_BASIC = 1;
  public final static int OVERLAY_MASK_L2R2 = 2;
  public final static int OVERLAY_MASK_L3R3 = 4;
  public final static int OVERLAY_MASK_TOUCH_SCREEN_SWITCH = 8;
  public final static int OVERLAY_MASK_HIDE_TOGGLE = 16;
  private final static int OVERLAY_MASK_UTILITY =
          OVERLAY_MASK_TOUCH_SCREEN_SWITCH | OVERLAY_MASK_HIDE_TOGGLE;

  // wait 10 seconds without inputs before hiding
  private final static int OVERLAY_TIME_BEFORE_HIDE = 10;
  private final static float CONTROL_SCALE_STEP = 0.05f;

  private final static int POPUP_BACKGROUND_COLOR = 0xF21C1B20;
  private final static int POPUP_BORDER_COLOR = 0x33FFFFFF;
  private final static int POPUP_BUTTON_COLOR = 0xFF2E2C36;
  private final static int POPUP_TEXT_COLOR = 0xFFF4EFF4;
  private final static int POPUP_ACCENT_COLOR = 0xFFD0BCFF;
  private final static int POPUP_TRACK_COLOR = 0xFF4A4653;

  private final Set<InputOverlayDrawableButton> overlayButtons = new HashSet<>();
  private final Set<InputOverlayDrawableDpad> overlayDpads = new HashSet<>();
  private final Set<InputOverlayDrawableJoystick> overlayJoysticks = new HashSet<>();
  private final Runnable mHideOverlayTicker = new Runnable() {
    @Override
    public void run() {
      tick();
      postDelayed(this, 1000);
    }
  };

  private int mOverlayMask = 0;
  private boolean mIsInEditMode = false;
  private boolean mAutoHideEnabled = true;
  private boolean mAllowVirtualController = true;
  private boolean mControllerAttached = false;
  private InputOverlayDrawableButton mButtonBeingConfigured;
  private InputOverlayDrawableDpad mDpadBeingConfigured;
  private InputOverlayDrawableJoystick mJoystickBeingConfigured;
  private int mConfiguredPointerId = -1;
  private boolean mResizingControl = false;
  private int mResizePointerId1 = -1;
  private int mResizePointerId2 = -1;
  private float mResizeLastDistance = 0f;
  private float mResizeStartScale = 1f;
  private float mResizeCurrentScale = 1f;
  private Rect mResizeStartBounds;
  private float mScale = 1.0f;
  private int mOpacity = 100;
  private OverlayLayout mLayout;
  private final float mDensity;
  private final Paint mPopupPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Rect mPopupRect = new Rect();
  private final Rect mPopupMinusRect = new Rect();
  private final Rect mPopupSliderRect = new Rect();
  private final Rect mPopupPlusRect = new Rect();
  private int mSelectedControlId = -1;
  private boolean mPopupAboveControl = true;
  private float mPopupPointerX = 0f;
  private boolean mPopupTouchActive = false;
  private int mPopupPointerId = -1;
  private boolean mPopupSliderDragging = false;
  private float mPopupSliderStartScale = 1f;
  private float mPopupSliderPreviewScale = 1f;
  private Rect mPopupSliderStartBounds;

  // last Time the screen was touched
  private long mlastTouchTime;
  // is the overlay hidden because we didn't used it for long enough ?
  private boolean mShowingOverlay = true;
  // hide overlay manually while keeping the touch utility buttons available
  private boolean mHideOverlayButtons = false;

  /**
   * Resizes a {@link Bitmap} by a given scale factor
   *
   * @param context The current {@link Context}
   * @param bitmap  The {@link Bitmap} to scale.
   * @param scale   The scale factor for the bitmap.
   * @return The scaled {@link Bitmap}
   */
  public static Bitmap resizeBitmap(Context context, Bitmap bitmap, float scale)
  {
    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int minDimension = Math.min(dm.widthPixels, dm.heightPixels);
    int maxBitmapDimension = Math.max(bitmap.getWidth(), bitmap.getHeight());
    float bitmapScale = scale * minDimension / maxBitmapDimension;

    return Bitmap.createScaledBitmap(bitmap,
            (int) (bitmap.getWidth() * bitmapScale),
            (int) (bitmap.getHeight() * bitmapScale),
            true);
  }

  /**
   * Constructor
   *
   * @param context The current {@link Context}.
   * @param attrs   {@link AttributeSet} for parsing XML attributes.
   */
  public InputOverlay(Context context/*, AttributeSet attrs*/)
  {
    super(context/*, attrs*/);
    mDensity = context.getResources().getDisplayMetrics().density;

    // Set the on touch listener.
    // Do not register the overlay as a touch listener
    // Instead let EmuSurface forward touch events
    setOnTouchListener(this);

    // Force draw
    setWillNotDraw(false);

    // Request focus for the overlay so it has priority on presses.
    requestFocus();

    applyResolvedState(OverlayStore.loadGlobalState(getContext()), false);

    refreshControls();
    resetHideTimer();
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    if ((w != oldw || h != oldh) && w > 0 && h > 0) {
      refreshControls();
    }
  }

  private void startHideTimer() {
    removeCallbacks(mHideOverlayTicker);
    postDelayed(mHideOverlayTicker, 1000);
  }

  private void stopHideTimer() {
    removeCallbacks(mHideOverlayTicker);
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    startHideTimer();
    updateVirtualControllerState();
  }

  @Override
  protected void onDetachedFromWindow() {
    stopHideTimer();
    releaseAllInputs();
    detachVirtualController();
    super.onDetachedFromWindow();
  }

  private void resetHideTimer(){
    if(!mShowingOverlay)
      invalidate();

    mShowingOverlay = true;
    mlastTouchTime = System.currentTimeMillis();
  }

  public void tick(){
    if(mOverlayMask == 0 || !mShowingOverlay || isInEditMode() || !mAutoHideEnabled)
      return;

    long current_time = System.currentTimeMillis();
    if (current_time - mlastTouchTime >= OVERLAY_TIME_BEFORE_HIDE * 1000) {
      mShowingOverlay = false;
      invalidate();
    }
  }

  public void setState(int overlay_mask){
    if(mOverlayMask != overlay_mask){
      mOverlayMask = overlay_mask;
      invalidate();
    }

    resetHideTimer();
    updateVirtualControllerState();
  }

  public int getOverlayMask() {
    return mOverlayMask;
  }

  public void releaseAllInputs() {
    for (InputOverlayDrawableButton button : overlayButtons) {
      if ((button.getRole() & OVERLAY_MASK_UTILITY) == 0) {
        setButton(button.getControl(), false);
      }
      button.setPressedState(false);
      button.setTrackId(-1);
    }

    for (InputOverlayDrawableDpad dpad : overlayDpads) {
      for (int i = 0; i < 4; i++) {
        setButton(dpad.getControl(i), false);
      }
      dpad.setState(InputOverlayDrawableDpad.STATE_DEFAULT);
      dpad.setTrackId(-1);
    }

    for (InputOverlayDrawableJoystick joystick : overlayJoysticks) {
      setAxis(joystick.getXControl(), (short)0);
      setAxis(joystick.getYControl(), (short)0);
      joystick.release();
    }

    invalidate();
  }

  public void draw(Canvas canvas)
  {
    super.draw(canvas);

    if (mOverlayMask == 0 || !mShowingOverlay)
      return;

    for (InputOverlayDrawableButton button : overlayButtons)
    {
      int role = button.getRole();

      if (mHideOverlayButtons) {
        if ((role & OVERLAY_MASK_UTILITY) == 0 || (role & mOverlayMask) == 0)
          continue;
      } else if ((role & mOverlayMask) == 0) {
        continue;
      }

      button.draw(canvas);
    }

    if (!mHideOverlayButtons)
    {
      for (InputOverlayDrawableDpad dpad : overlayDpads)
      {
        dpad.draw(canvas);
      }

      for (InputOverlayDrawableJoystick joystick : overlayJoysticks)
      {
        joystick.draw(canvas);
      }
    }

    if (mIsInEditMode && updatePopupLayout())
    {
      drawControlSizePopup(canvas);
    }
  }

  @Override
  public boolean onTouch(View v, MotionEvent event)
  {
    if (mOverlayMask == 0)
      return false;

    if(!mAllowVirtualController && !isInEditMode())
      return false;

    resetHideTimer();

    if (isInEditMode())
      return onTouchWhileEditing(event);

    int action = event.getActionMasked();
    boolean firstPointer = action != MotionEvent.ACTION_POINTER_DOWN &&
            action != MotionEvent.ACTION_POINTER_UP;
    int pointerIndex = firstPointer ? 0 : event.getActionIndex();
    // track if the overlay is concerned this this action
    boolean concerned = false;



    for (InputOverlayDrawableButton button : overlayButtons)
    {
      int buttonRole = button.getRole();
      int legacyId = button.getLegacyId();

      if (mHideOverlayButtons &&
              (((buttonRole & OVERLAY_MASK_UTILITY) == 0) || (buttonRole & mOverlayMask) == 0))
          continue;
      else if ((buttonRole & mOverlayMask) == 0)
          continue;

      // Determine the button state to apply based on the MotionEvent action flag.
      switch (action)
      {
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_POINTER_DOWN:
          // If a pointer enters the bounds of a button, press that button.
          if (button.getBounds()
                  .contains((int) event.getX(pointerIndex), (int) event.getY(pointerIndex)))
          {
            button.setPressedState(true);
            button.setTrackId(event.getPointerId(pointerIndex));
            concerned = true;

            if (legacyId == ButtonType.BUTTON_TOUCH_SWITCH)
              setTouchState(button.getPressed());
            else if (legacyId == ButtonType.BUTTON_TOUCH_HIDE)
              mHideOverlayButtons = !mHideOverlayButtons;
            else
              setButton(button.getControl(), true);
          }
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_POINTER_UP:
          // If a pointer ends, release the button it was pressing.
          if (button.getTrackId() == event.getPointerId(pointerIndex))
          {
            button.setPressedState(false);

            if (legacyId != ButtonType.BUTTON_TOUCH_SWITCH &&
                    legacyId != ButtonType.BUTTON_TOUCH_HIDE)
              setButton(button.getControl(), false);

            button.setTrackId(-1);
            concerned = true;
          }
          break;
      }
    }

    if (!mHideOverlayButtons)
    {
      for (InputOverlayDrawableDpad dpad : overlayDpads)
      {
        // Determine the button state to apply based on the MotionEvent action flag.
        switch (event.getAction() & MotionEvent.ACTION_MASK)
        {
          case MotionEvent.ACTION_DOWN:
          case MotionEvent.ACTION_POINTER_DOWN:
            // If a pointer enters the bounds of a button, press that button.
            if (dpad.getBounds()
                    .contains((int) event.getX(pointerIndex), (int) event.getY(pointerIndex)))
            {
              dpad.setTrackId(event.getPointerId(pointerIndex));
              concerned = true;
            }
          case MotionEvent.ACTION_MOVE:
            if (dpad.getTrackId() == event.getPointerId(pointerIndex))
            {
              concerned = true;
              // Up, Down, Left, Right
              boolean[] dpadPressed = {false, false, false, false};

              if (dpad.getBounds().top + (dpad.getHeight() / 3) > (int) event.getY(pointerIndex))
                dpadPressed[0] = true;
              if (dpad.getBounds().bottom - (dpad.getHeight() / 3) < (int) event.getY(pointerIndex))
                dpadPressed[1] = true;
              if (dpad.getBounds().left + (dpad.getWidth() / 3) > (int) event.getX(pointerIndex))
                dpadPressed[2] = true;
              if (dpad.getBounds().right - (dpad.getWidth() / 3) < (int) event.getX(pointerIndex))
                dpadPressed[3] = true;

              // Press buttons
              for (int i = 0; i < dpadPressed.length; i++)
              {
                if (dpadPressed[i])
                  setButton(dpad.getControl(i), true);
              }
              setDpadState(dpad, dpadPressed[0], dpadPressed[1], dpadPressed[2], dpadPressed[3]);
            }
            break;
          case MotionEvent.ACTION_UP:
          case MotionEvent.ACTION_POINTER_UP:
            // If a pointer ends, release the buttons.
            if (dpad.getTrackId() == event.getPointerId(pointerIndex))
            {
              concerned = true;
              for (int i = 0; i < 4; i++)
              {
                dpad.setState(InputOverlayDrawableDpad.STATE_DEFAULT);
                setButton(dpad.getControl(i), false);
              }
              dpad.setTrackId(-1);
            }
            break;
        }
      }

      for (InputOverlayDrawableJoystick joystick : overlayJoysticks)
      {
        if (joystick.TrackEvent(event))
        {
          concerned = true;

          int joyX = Math.round(joystick.getX() * (1 << 15));
          joyX = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, joyX));
          int joyY = Math.round(joystick.getY() * (1 << 15));
          joyY = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, joyY));
          setAxis(joystick.getXControl(), (short)joyX);
          setAxis(joystick.getYControl(), (short)joyY);
        }
      }
    }

    if (concerned)
      invalidate();

    return concerned;
  }

  public boolean onTouchWhileEditing(MotionEvent event)
  {
    int action = event.getActionMasked();

    if (mPopupTouchActive)
    {
      handlePopupTouch(event, action);
      return true;
    }

    if (action == MotionEvent.ACTION_DOWN && handlePopupTouchDown(event))
      return true;

    if (mResizingControl)
    {
      if (action == MotionEvent.ACTION_MOVE)
      {
        updateConfiguredControlResize(event);
        return true;
      }
      if (action == MotionEvent.ACTION_POINTER_UP)
      {
        int pointerId = event.getPointerId(event.getActionIndex());
        if (pointerId == mResizePointerId1 || pointerId == mResizePointerId2)
        {
          updateConfiguredControlResize(event);
          finishConfiguredControlResize();
        }
        return true;
      }
      if (action == MotionEvent.ACTION_UP)
      {
        finishConfiguredControlResize();
        return true;
      }
      if (action == MotionEvent.ACTION_CANCEL)
      {
        cancelConfiguredControlResize();
        return true;
      }
      return true;
    }

    if (action == MotionEvent.ACTION_POINTER_DOWN && hasConfiguredControl())
    {
      if (startConfiguredControlResize(event))
        return true;
    }

    if (action == MotionEvent.ACTION_CANCEL)
    {
      refreshControls();
      return true;
    }

    int pointerIndex = event.getActionIndex();
    int fingerPositionX = (int) event.getX(pointerIndex);
    int fingerPositionY = (int) event.getY(pointerIndex);

    // Maybe combine Button and Joystick as subclasses of the same parent?
    // Or maybe create an interface like IMoveableHUDControl?
    boolean intersect = false;

    for (InputOverlayDrawableButton button : overlayButtons)
    {
      // Determine the button state to apply based on the MotionEvent action flag.
      switch (action)
      {
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_POINTER_DOWN:
          // If no button is being moved now, remember the currently touched button to move.
          if (!hasConfiguredControl() &&
                  button.getBounds().contains(fingerPositionX, fingerPositionY))
          {
            mButtonBeingConfigured = button;
            mConfiguredPointerId = event.getPointerId(pointerIndex);
            selectControl(button.getLegacyId());
            mButtonBeingConfigured.onConfigureTouch(event, pointerIndex);
            intersect = true;
          }
          break;
        case MotionEvent.ACTION_MOVE:
          if (mButtonBeingConfigured != null)
          {
            int configuredPointerIndex = findConfiguredPointerIndex(event);
            if (configuredPointerIndex >= 0)
              mButtonBeingConfigured.onConfigureTouch(event, configuredPointerIndex);
            invalidate();
            return true;
          }
          break;

        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_POINTER_UP:
          if (mButtonBeingConfigured == button && isConfiguredPointer(event, pointerIndex))
          {
            // Persist button position by saving new place.
            saveControlPosition(mButtonBeingConfigured.getLegacyId(),
                    mButtonBeingConfigured.getBounds().left,
                    mButtonBeingConfigured.getBounds().top);
            mButtonBeingConfigured = null;
            mConfiguredPointerId = -1;
            intersect = true;
          }
          break;
      }
    }

    for (InputOverlayDrawableDpad dpad : overlayDpads)
    {
      // Determine the button state to apply based on the MotionEvent action flag.
      switch (action)
      {
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_POINTER_DOWN:
          // If no button is being moved now, remember the currently touched button to move.
          if (!hasConfiguredControl() &&
                  dpad.getBounds().contains(fingerPositionX, fingerPositionY))
          {
            mDpadBeingConfigured = dpad;
            mConfiguredPointerId = event.getPointerId(pointerIndex);
            selectControl(dpad.getLegacyId());
            mDpadBeingConfigured.onConfigureTouch(event, pointerIndex);
            intersect = true;
          }
          break;
        case MotionEvent.ACTION_MOVE:
          if (mDpadBeingConfigured != null)
          {
            int configuredPointerIndex = findConfiguredPointerIndex(event);
            if (configuredPointerIndex >= 0)
              mDpadBeingConfigured.onConfigureTouch(event, configuredPointerIndex);
            invalidate();
            return true;
          }
          break;

        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_POINTER_UP:
          if (mDpadBeingConfigured == dpad && isConfiguredPointer(event, pointerIndex))
          {
            // Persist button position by saving new place.
            saveControlPosition(mDpadBeingConfigured.getLegacyId(),
                    mDpadBeingConfigured.getBounds().left,
                    mDpadBeingConfigured.getBounds().top);
            mDpadBeingConfigured = null;
            mConfiguredPointerId = -1;
            intersect = true;
          }
          break;
      }
    }

    for (InputOverlayDrawableJoystick joystick : overlayJoysticks)
    {
      switch (action)
      {
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_POINTER_DOWN:
          if (!hasConfiguredControl() &&
                  joystick.getBounds().contains(fingerPositionX, fingerPositionY))
          {
            mJoystickBeingConfigured = joystick;
            mConfiguredPointerId = event.getPointerId(pointerIndex);
            selectControl(joystick.getLegacyId());
            mJoystickBeingConfigured.onConfigureTouch(event, pointerIndex);
            intersect = true;
          }
          break;
        case MotionEvent.ACTION_MOVE:
          if (mJoystickBeingConfigured != null)
          {
            int configuredPointerIndex = findConfiguredPointerIndex(event);
            if (configuredPointerIndex >= 0)
              mJoystickBeingConfigured.onConfigureTouch(event, configuredPointerIndex);
            invalidate();
            return true;
          }
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_POINTER_UP:
          if (mJoystickBeingConfigured != null && isConfiguredPointer(event, pointerIndex))
          {
            saveControlPosition(mJoystickBeingConfigured.getLegacyId(),
                    mJoystickBeingConfigured.getBounds().left,
                    mJoystickBeingConfigured.getBounds().top);
            mJoystickBeingConfigured = null;
            mConfiguredPointerId = -1;
            intersect = true;
          }
          break;
      }
    }

    if (action == MotionEvent.ACTION_DOWN && !intersect && mSelectedControlId >= 0)
    {
      clearSelectedControl();
      return true;
    }

    return intersect;
  }

  private int findConfiguredPointerIndex(MotionEvent event)
  {
    return mConfiguredPointerId >= 0 ? event.findPointerIndex(mConfiguredPointerId) : -1;
  }

  private boolean isConfiguredPointer(MotionEvent event, int pointerIndex)
  {
    return event.getPointerId(pointerIndex) == mConfiguredPointerId;
  }

  private float dp(float value)
  {
    return value * mDensity;
  }

  private Rect getControlBoundsById(int controlId)
  {
    for (InputOverlayDrawableButton button : overlayButtons)
    {
      if (button.getLegacyId() == controlId)
        return button.getBounds();
    }
    for (InputOverlayDrawableDpad dpad : overlayDpads)
    {
      if (dpad.getLegacyId() == controlId)
        return dpad.getBounds();
    }
    for (InputOverlayDrawableJoystick joystick : overlayJoysticks)
    {
      if (joystick.getLegacyId() == controlId)
        return joystick.getBounds();
    }
    return null;
  }

  private void setControlBoundsById(int controlId, Rect bounds)
  {
    for (InputOverlayDrawableButton button : overlayButtons)
    {
      if (button.getLegacyId() == controlId)
      {
        button.setScaledBounds(bounds);
        return;
      }
    }
    for (InputOverlayDrawableDpad dpad : overlayDpads)
    {
      if (dpad.getLegacyId() == controlId)
      {
        dpad.setScaledBounds(bounds);
        return;
      }
    }
    for (InputOverlayDrawableJoystick joystick : overlayJoysticks)
    {
      if (joystick.getLegacyId() == controlId)
      {
        joystick.setScaledBounds(bounds);
        return;
      }
    }
  }

  private void selectControl(int controlId)
  {
    if (mSelectedControlId == controlId)
      return;
    mSelectedControlId = controlId;
    resetPopupSliderState();
    updatePopupLayout();
    invalidate();
  }

  private void clearSelectedControl()
  {
    resetPopupSliderState();
    mPopupTouchActive = false;
    mPopupPointerId = -1;
    mSelectedControlId = -1;
    invalidate();
  }

  private void resetPopupSliderState()
  {
    mPopupSliderDragging = false;
    mPopupSliderStartScale = 1f;
    mPopupSliderPreviewScale = 1f;
    mPopupSliderStartBounds = null;
  }

  private float getSelectedControlScale()
  {
    if (mPopupSliderDragging)
      return mPopupSliderPreviewScale;
    if (mResizingControl && mSelectedControlId == getConfiguredControlId())
      return mResizeCurrentScale;
    return mLayout != null ? mLayout.scaleFor(mSelectedControlId) : 1f;
  }

  private boolean handlePopupTouchDown(MotionEvent event)
  {
    if (mSelectedControlId < 0 || !updatePopupLayout())
      return false;
    int x = (int) event.getX(0);
    int y = (int) event.getY(0);
    if (!mPopupRect.contains(x, y))
      return false;

    mPopupTouchActive = true;
    mPopupPointerId = event.getPointerId(0);
    if (mPopupMinusRect.contains(x, y))
      adjustSelectedControlScale(-CONTROL_SCALE_STEP);
    else if (mPopupPlusRect.contains(x, y))
      adjustSelectedControlScale(CONTROL_SCALE_STEP);
    else if (mPopupSliderRect.contains(x, y))
      beginPopupSliderDrag(mPopupPointerId, event.getX(0));
    return true;
  }

  private void handlePopupTouch(MotionEvent event, int action)
  {
    if (action == MotionEvent.ACTION_MOVE)
    {
      if (mPopupSliderDragging)
      {
        int pointerIndex = event.findPointerIndex(mPopupPointerId);
        if (pointerIndex >= 0)
          updatePopupSliderFromX(event.getX(pointerIndex));
      }
      return;
    }

    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
    {
      int pointerId = event.getPointerId(event.getActionIndex());
      if (pointerId != mPopupPointerId)
        return;
      if (mPopupSliderDragging)
      {
        int pointerIndex = event.findPointerIndex(mPopupPointerId);
        if (pointerIndex >= 0)
          updatePopupSliderFromX(event.getX(pointerIndex));
        finishPopupSliderDrag(true);
      }
      mPopupTouchActive = false;
      mPopupPointerId = -1;
      return;
    }

    if (action == MotionEvent.ACTION_CANCEL)
    {
      if (mPopupSliderDragging)
        finishPopupSliderDrag(false);
      mPopupTouchActive = false;
      mPopupPointerId = -1;
    }
  }

  private void adjustSelectedControlScale(float delta)
  {
    if (mSelectedControlId < 0 || mLayout == null)
      return;
    Rect bounds = getControlBoundsById(mSelectedControlId);
    if (bounds == null)
      return;
    float currentScale = mLayout.scaleFor(mSelectedControlId);
    float newScale = Math.round((currentScale + delta) * 100f) / 100f;
    newScale = OverlayStore.normalizeControlScale(newScale);
    if (Math.abs(newScale - currentScale) < 0.0001f)
      return;

    Rect scaledBounds = scaleBoundsAroundCenter(bounds, currentScale, newScale);
    commitControlTransform(mSelectedControlId, scaledBounds, newScale);
    updatePopupLayout();
    invalidate();
  }

  private Rect scaleBoundsAroundCenter(Rect bounds, float currentScale, float newScale)
  {
    float ratio = newScale / currentScale;
    int width = Math.max(1, Math.round(bounds.width() * ratio));
    int height = Math.max(1, Math.round(bounds.height() * ratio));
    int centerX = bounds.centerX();
    int centerY = bounds.centerY();
    int left = Math.round(centerX - width / 2f);
    int top = Math.round(centerY - height / 2f);
    return new Rect(left, top, left + width, top + height);
  }

  private void commitControlTransform(int controlId, Rect bounds, float scale)
  {
    if (mLayout == null || bounds == null)
      return;
    LayoutBounds layoutBounds = resolveLayoutBounds();
    float normalizedX = layoutBounds.width > 0 ? (float) bounds.left / layoutBounds.width : 0f;
    float normalizedY = layoutBounds.height > 0 ? (float) bounds.top / layoutBounds.height : 0f;
    OverlayLayout updatedLayout = mLayout
            .withPosition(controlId, normalizedX, normalizedY)
            .withScale(controlId, scale)
            .normalized();
    if (!updatedLayout.equals(mLayout))
      setLayout(updatedLayout, true);
    else
      refreshControls();
  }

  private void beginPopupSliderDrag(int pointerId, float x)
  {
    if (mSelectedControlId < 0 || mLayout == null)
      return;
    Rect bounds = getControlBoundsById(mSelectedControlId);
    if (bounds == null)
      return;
    mPopupSliderDragging = true;
    mPopupPointerId = pointerId;
    mPopupSliderStartBounds = new Rect(bounds);
    mPopupSliderStartScale = mLayout.scaleFor(mSelectedControlId);
    mPopupSliderPreviewScale = mPopupSliderStartScale;
    updatePopupSliderFromX(x);
  }

  private void updatePopupSliderFromX(float x)
  {
    if (!mPopupSliderDragging || mPopupSliderStartBounds == null)
      return;
    float knobRadius = dp(8f);
    float trackLeft = mPopupSliderRect.left + knobRadius;
    float trackRight = mPopupSliderRect.right - knobRadius;
    float fraction = trackRight > trackLeft ? (x - trackLeft) / (trackRight - trackLeft) : 0f;
    fraction = Math.max(0f, Math.min(1f, fraction));
    float newScale = OverlayStore.MIN_CONTROL_SCALE + fraction *
            (OverlayStore.MAX_CONTROL_SCALE - OverlayStore.MIN_CONTROL_SCALE);
    newScale = Math.round(newScale * 100f) / 100f;
    newScale = OverlayStore.normalizeControlScale(newScale);
    if (Math.abs(newScale - mPopupSliderPreviewScale) < 0.0001f)
      return;

    mPopupSliderPreviewScale = newScale;
    Rect scaledBounds = scaleBoundsAroundCenter(
            mPopupSliderStartBounds, mPopupSliderStartScale, newScale);
    setControlBoundsById(mSelectedControlId, scaledBounds);
    updatePopupLayout();
    invalidate();
  }

  private void finishPopupSliderDrag(boolean commit)
  {
    if (!mPopupSliderDragging)
      return;
    int controlId = mSelectedControlId;
    float newScale = mPopupSliderPreviewScale;
    Rect startBounds = mPopupSliderStartBounds;
    mPopupSliderDragging = false;
    mPopupSliderStartBounds = null;
    mPopupSliderStartScale = 1f;
    mPopupSliderPreviewScale = 1f;
    if (controlId < 0 || startBounds == null)
      return;

    if (commit)
    {
      Rect currentBounds = getControlBoundsById(controlId);
      commitControlTransform(controlId, currentBounds != null ? currentBounds : startBounds, newScale);
    }
    else
    {
      setControlBoundsById(controlId, new Rect(startBounds));
      invalidate();
    }
  }

  private boolean updatePopupLayout()
  {
    if (mSelectedControlId < 0)
      return false;
    Rect controlBounds = getControlBoundsById(mSelectedControlId);
    if (controlBounds == null)
      return false;

    LayoutBounds layoutBounds = resolveLayoutBounds();
    int screenWidth = layoutBounds.width;
    int screenHeight = layoutBounds.height;
    if (screenWidth <= 0 || screenHeight <= 0)
      return false;

    int margin = Math.round(dp(8f));
    int gap = Math.round(dp(10f));
    int pointerSize = Math.round(dp(6f));
    int popupWidth = Math.min(Math.round(dp(236f)), Math.max(1, screenWidth - margin * 2));
    int popupHeight = Math.round(dp(56f));

    int centerX = controlBounds.centerX();
    int left = Math.max(margin,
            Math.min(centerX - popupWidth / 2, screenWidth - margin - popupWidth));
    int aboveTop = controlBounds.top - gap - popupHeight;
    int belowTop = controlBounds.bottom + gap;
    int top;
    if (aboveTop >= margin)
      top = aboveTop;
    else if (belowTop + popupHeight <= screenHeight - margin)
      top = belowTop;
    else
      top = Math.max(margin,
              Math.min(screenHeight - margin - popupHeight, aboveTop));

    mPopupRect.set(left, top, left + popupWidth, top + popupHeight);
    mPopupAboveControl = mPopupRect.bottom <= controlBounds.top;

    float minPointerX = left + dp(14f) + pointerSize;
    float maxPointerX = left + popupWidth - dp(14f) - pointerSize;
    mPopupPointerX = centerX;
    if (maxPointerX >= minPointerX)
      mPopupPointerX = Math.max(minPointerX, Math.min(mPopupPointerX, maxPointerX));

    int padding = Math.round(dp(10f));
    int buttonSize = Math.round(dp(32f));
    int itemGap = Math.round(dp(8f));
    int valueWidth = Math.round(dp(44f));
    int sliderWidth = Math.max(1,
            popupWidth - padding * 2 - buttonSize * 2 - valueWidth - itemGap * 3);
    int centerY = top + popupHeight / 2;
    int x = left + padding;
    mPopupMinusRect.set(x, centerY - buttonSize / 2, x + buttonSize, centerY + buttonSize / 2);
    x += buttonSize + itemGap;
    mPopupSliderRect.set(x, centerY - buttonSize / 2, x + sliderWidth, centerY + buttonSize / 2);
    x += sliderWidth + itemGap;
    mPopupPlusRect.set(x, centerY - buttonSize / 2, x + buttonSize, centerY + buttonSize / 2);
    return true;
  }

  private void drawControlSizePopup(Canvas canvas)
  {
    Paint paint = mPopupPaint;
    float radius = dp(14f);
    float pointerSize = dp(6f);

    paint.setStyle(Paint.Style.FILL);
    paint.setColor(POPUP_BACKGROUND_COLOR);
    canvas.drawRoundRect(mPopupRect.left, mPopupRect.top, mPopupRect.right, mPopupRect.bottom,
            radius, radius, paint);

    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(dp(1f));
    paint.setColor(POPUP_BORDER_COLOR);
    canvas.drawRoundRect(mPopupRect.left, mPopupRect.top, mPopupRect.right, mPopupRect.bottom,
            radius, radius, paint);

    Path pointer = new Path();
    if (mPopupAboveControl)
    {
      pointer.moveTo(mPopupPointerX - pointerSize, mPopupRect.bottom - 1f);
      pointer.lineTo(mPopupPointerX + pointerSize, mPopupRect.bottom - 1f);
      pointer.lineTo(mPopupPointerX, mPopupRect.bottom + pointerSize);
    }
    else
    {
      pointer.moveTo(mPopupPointerX - pointerSize, mPopupRect.top + 1f);
      pointer.lineTo(mPopupPointerX + pointerSize, mPopupRect.top + 1f);
      pointer.lineTo(mPopupPointerX, mPopupRect.top - pointerSize);
    }
    pointer.close();
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(POPUP_BACKGROUND_COLOR);
    canvas.drawPath(pointer, paint);

    drawPopupButton(canvas, mPopupMinusRect, "\u2212");
    drawPopupButton(canvas, mPopupPlusRect, "+");

    float scale = OverlayStore.normalizeControlScale(getSelectedControlScale());
    float fraction = (scale - OverlayStore.MIN_CONTROL_SCALE) /
            (OverlayStore.MAX_CONTROL_SCALE - OverlayStore.MIN_CONTROL_SCALE);
    fraction = Math.max(0f, Math.min(1f, fraction));
    float knobRadius = dp(8f);
    float trackLeft = mPopupSliderRect.left + knobRadius;
    float trackRight = mPopupSliderRect.right - knobRadius;
    float trackY = mPopupSliderRect.exactCenterY();
    float knobX = trackLeft + fraction * (trackRight - trackLeft);

    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeWidth(dp(4f));
    paint.setColor(POPUP_TRACK_COLOR);
    canvas.drawLine(trackLeft, trackY, trackRight, trackY, paint);
    paint.setColor(POPUP_ACCENT_COLOR);
    canvas.drawLine(trackLeft, trackY, knobX, trackY, paint);

    paint.setStyle(Paint.Style.FILL);
    paint.setColor(POPUP_ACCENT_COLOR);
    canvas.drawCircle(knobX, trackY, knobRadius, paint);

    String valueText = Math.round(scale * 100f) + "%";
    float valueCenterX = mPopupRect.right - dp(10f) - dp(44f) / 2f;
    paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    paint.setTextSize(dp(13f));
    paint.setTextAlign(Paint.Align.CENTER);
    Paint.FontMetrics fontMetrics = paint.getFontMetrics();
    float baseline = mPopupRect.exactCenterY() - (fontMetrics.ascent + fontMetrics.descent) / 2f;
    canvas.drawText(valueText, valueCenterX, baseline, paint);
  }

  private void drawPopupButton(Canvas canvas, Rect rect, String label)
  {
    Paint paint = mPopupPaint;
    float radius = dp(8f);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(POPUP_BUTTON_COLOR);
    canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, radius, radius, paint);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(dp(1f));
    paint.setColor(POPUP_BORDER_COLOR);
    canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, radius, radius, paint);

    paint.setStyle(Paint.Style.FILL);
    paint.setColor(POPUP_TEXT_COLOR);
    paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    paint.setTextSize(dp(18f));
    paint.setTextAlign(Paint.Align.CENTER);
    Paint.FontMetrics fontMetrics = paint.getFontMetrics();
    float baseline = rect.exactCenterY() - (fontMetrics.ascent + fontMetrics.descent) / 2f;
    canvas.drawText(label, rect.exactCenterX(), baseline, paint);
  }

  private boolean hasConfiguredControl()
  {
    return mButtonBeingConfigured != null
            || mDpadBeingConfigured != null
            || mJoystickBeingConfigured != null;
  }

  private int getConfiguredControlId()
  {
    if (mButtonBeingConfigured != null)
      return mButtonBeingConfigured.getLegacyId();
    if (mDpadBeingConfigured != null)
      return mDpadBeingConfigured.getLegacyId();
    if (mJoystickBeingConfigured != null)
      return mJoystickBeingConfigured.getLegacyId();
    return -1;
  }

  private Rect getConfiguredControlBounds()
  {
    if (mButtonBeingConfigured != null)
      return mButtonBeingConfigured.getBounds();
    if (mDpadBeingConfigured != null)
      return mDpadBeingConfigured.getBounds();
    if (mJoystickBeingConfigured != null)
      return mJoystickBeingConfigured.getBounds();
    return null;
  }

  private void setConfiguredControlBounds(Rect bounds)
  {
    if (mButtonBeingConfigured != null)
      mButtonBeingConfigured.setScaledBounds(bounds);
    else if (mDpadBeingConfigured != null)
      mDpadBeingConfigured.setScaledBounds(bounds);
    else if (mJoystickBeingConfigured != null)
      mJoystickBeingConfigured.setScaledBounds(bounds);
  }

  private void resetConfiguredControlState()
  {
    mButtonBeingConfigured = null;
    mDpadBeingConfigured = null;
    mJoystickBeingConfigured = null;
    mConfiguredPointerId = -1;
    mResizingControl = false;
    mResizePointerId1 = -1;
    mResizePointerId2 = -1;
    mResizeLastDistance = 0f;
    mResizeStartScale = 1f;
    mResizeCurrentScale = 1f;
    mResizeStartBounds = null;
  }

  private boolean startConfiguredControlResize(MotionEvent event)
  {
    if (mLayout == null)
      return false;
    Rect bounds = getConfiguredControlBounds();
    int controlId = getConfiguredControlId();
    if (bounds == null || controlId < 0 || bounds.width() <= 0 || bounds.height() <= 0)
      return false;

    int newPointerIndex = event.getActionIndex();
    int firstPointerIndex = mConfiguredPointerId >= 0
            ? event.findPointerIndex(mConfiguredPointerId) : -1;
    if (firstPointerIndex < 0)
    {
      for (int i = 0; i < event.getPointerCount(); i++)
      {
        if (i != newPointerIndex)
        {
          firstPointerIndex = i;
          break;
        }
      }
    }
    if (firstPointerIndex < 0)
      return false;

    float dx = event.getX(newPointerIndex) - event.getX(firstPointerIndex);
    float dy = event.getY(newPointerIndex) - event.getY(firstPointerIndex);
    mResizePointerId1 = event.getPointerId(firstPointerIndex);
    mResizePointerId2 = event.getPointerId(newPointerIndex);
    mResizeLastDistance = Math.max(1f, (float) Math.hypot(dx, dy));
    mResizeStartBounds = new Rect(bounds);
    mResizeStartScale = mLayout.scaleFor(controlId);
    mResizeCurrentScale = mResizeStartScale;
    mResizingControl = true;
    return true;
  }

  private void updateConfiguredControlResize(MotionEvent event)
  {
    int pointerIndex1 = event.findPointerIndex(mResizePointerId1);
    int pointerIndex2 = event.findPointerIndex(mResizePointerId2);
    if (pointerIndex1 < 0 || pointerIndex2 < 0 || mResizeStartBounds == null)
      return;

    float dx = event.getX(pointerIndex2) - event.getX(pointerIndex1);
    float dy = event.getY(pointerIndex2) - event.getY(pointerIndex1);
    float distance = (float) Math.hypot(dx, dy);
    if (distance <= 0f)
      return;

    float ratio = distance / mResizeLastDistance;
    mResizeLastDistance = distance;
    float newScale = OverlayStore.normalizeControlScale(mResizeCurrentScale * ratio);
    if (newScale == mResizeCurrentScale)
      return;

    mResizeCurrentScale = newScale;
    float visualRatio = newScale / mResizeStartScale;
    int width = Math.max(1, Math.round(mResizeStartBounds.width() * visualRatio));
    int height = Math.max(1, Math.round(mResizeStartBounds.height() * visualRatio));
    int centerX = mResizeStartBounds.centerX();
    int centerY = mResizeStartBounds.centerY();
    int left = Math.round(centerX - width / 2f);
    int top = Math.round(centerY - height / 2f);

    setConfiguredControlBounds(new Rect(left, top, left + width, top + height));
    invalidate();
  }

  private void finishConfiguredControlResize()
  {
    int controlId = getConfiguredControlId();
    Rect bounds = getConfiguredControlBounds();
    float newScale = mResizeCurrentScale;
    resetConfiguredControlState();

    if (controlId >= 0 && bounds != null && mLayout != null)
    {
      commitControlTransform(controlId, new Rect(bounds), newScale);
      return;
    }

    refreshControls();
  }

  private void cancelConfiguredControlResize()
  {
    if (mResizeStartBounds != null)
      setConfiguredControlBounds(new Rect(mResizeStartBounds));
    resetConfiguredControlState();
    invalidate();
  }

  private void setDpadState(InputOverlayDrawableDpad dpad, boolean up, boolean down, boolean left,
          boolean right)
  {
    if (up)
    {
      if (left)
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_UP_LEFT);
      else if (right)
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_UP_RIGHT);
      else
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_UP);
    }
    else if (down)
    {
      if (left)
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_DOWN_LEFT);
      else if (right)
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_DOWN_RIGHT);
      else
        dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_DOWN);
    }
    else if (left)
    {
      dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_LEFT);
    }
    else if (right)
    {
      dpad.setState(InputOverlayDrawableDpad.STATE_PRESSED_RIGHT);
    }
  }


  private void addVitaOverlayControls(LayoutBounds layoutBounds, OverlayLayout layout)
  {
      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_cross,
              R.drawable.button_cross_pressed, ButtonType.BUTTON_CROSS, ControlId.a,
              OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_circle,
              R.drawable.button_circle_pressed, ButtonType.BUTTON_CIRCLE, ControlId.b,
              OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_square,
              R.drawable.button_square_pressed, ButtonType.BUTTON_SQUARE, ControlId.x,
              OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_triangle,
              R.drawable.button_triangle_pressed, ButtonType.BUTTON_TRIANGLE, ControlId.y,
              OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));
      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_start,
              R.drawable.button_start_pressed, ButtonType.BUTTON_START,
              ControlId.start, OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_ps,
            R.drawable.button_ps_pressed, ButtonType.BUTTON_PS,
            ControlId.guide, OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_select,
              R.drawable.button_select_pressed, ButtonType.BUTTON_SELECT,
              ControlId.select, OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_l,
              R.drawable.button_l_pressed, ButtonType.TRIGGER_L,
              ControlId.l1, OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));
      overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_r,
              R.drawable.button_r_pressed, ButtonType.TRIGGER_R,
              ControlId.r1, OVERLAY_MASK_BASIC, layout, layoutBounds, mScale, mOpacity));

    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_l2,
            R.drawable.button_l2_pressed, ButtonType.TRIGGER_L2,
            ControlId.l2, OVERLAY_MASK_L2R2, layout, layoutBounds, mScale, mOpacity));

    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_r2,
            R.drawable.button_r2_pressed, ButtonType.TRIGGER_R2,
            ControlId.r2, OVERLAY_MASK_L2R2, layout, layoutBounds, mScale, mOpacity));

    // L3 and R3
    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_l3,
            R.drawable.button_l3_pressed, ButtonType.TRIGGER_L3,
            ControlId.l3, OVERLAY_MASK_L3R3, layout, layoutBounds, mScale, mOpacity));

    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_r3,
            R.drawable.button_r3_pressed, ButtonType.TRIGGER_R3,
            ControlId.r3, OVERLAY_MASK_L3R3, layout, layoutBounds, mScale, mOpacity));

    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_touch_f,
            R.drawable.button_touch_b, ButtonType.BUTTON_TOUCH_SWITCH,
            ControlId.touch, OVERLAY_MASK_TOUCH_SCREEN_SWITCH, layout, layoutBounds, mScale, mOpacity));

    // show hide button
    overlayButtons.add(initializeOverlayButton(getContext(), R.drawable.button_hide,
            R.drawable.button_hide_pressed, ButtonType.BUTTON_TOUCH_HIDE,
            ControlId.touch, OVERLAY_MASK_HIDE_TOGGLE, layout, layoutBounds, mScale, mOpacity));

      overlayDpads.add(initializeOverlayDpad(getContext(), R.drawable.dpad_idle,
              R.drawable.dpad_up,
              R.drawable.dpad_up_left,
              ButtonType.DPAD_UP, ControlId.dup, ControlId.ddown,
              ControlId.dleft, ControlId.dright, layout, layoutBounds, mScale, mOpacity));

      overlayJoysticks.add(initializeOverlayJoystick(getContext(), R.drawable.joystick_range,
              R.drawable.joystick, R.drawable.joystick_pressed,
              ButtonType.STICK_LEFT, ControlId.axis_left_x,
              ControlId.axis_left_y, layout, layoutBounds, mScale, mOpacity));
      overlayJoysticks.add(initializeOverlayJoystick(getContext(), R.drawable.joystick_range,
              R.drawable.joystick, R.drawable.joystick_pressed,
              ButtonType.STICK_RIGHT, ControlId.axis_right_x,
              ControlId.axis_right_y, layout, layoutBounds, mScale, mOpacity));
  }

  public void refreshControls()
  {
    resetConfiguredControlState();
    resetPopupSliderState();
    // Remove all the overlay buttons from the HashSet.
    overlayButtons.clear();
    overlayDpads.clear();
    overlayJoysticks.clear();

    LayoutBounds layoutBounds = resolveLayoutBounds();
    addVitaOverlayControls(layoutBounds, mLayout);

    invalidate();
  }

  public void resetButtonPlacement()
  {
    setLayout(OverlayStore.defaultLayout(getContext()), true);
  }

  public void setScale(float scale){
    if (scale != mScale){
      mScale = scale;
      refreshControls();
    }
  }

  public void setOpacity(int opacity){
    if (opacity != mOpacity){
      mOpacity = opacity;
      refreshControls();
    }
  }

  private void saveControlPosition(int buttonType, int x, int y)
  {
    LayoutBounds layoutBounds = resolveLayoutBounds();
    float normalizedX = layoutBounds.width > 0 ? (float) x / layoutBounds.width : 0f;
    float normalizedY = layoutBounds.height > 0 ? (float) y / layoutBounds.height : 0f;
    OverlayLayout updatedLayout = mLayout.withPosition(buttonType, normalizedX, normalizedY);
    setLayout(updatedLayout, false);
  }

  /**
   * Initializes an InputOverlayDrawableButton, given by resId, with all of the
   * parameters set for it to be properly shown on the InputOverlay.
   * <p>
   * Position and appearance are fully resolved before returning the drawable.
   *
   * @param context      The current {@link Context}.
   * @param defaultResId The resource ID of the {@link Drawable} to get the {@link Bitmap} of (Default State).
   * @param pressedResId The resource ID of the {@link Drawable} to get the {@link Bitmap} of (Pressed State).
   * @param legacyId     Legacy identifier for the button the InputOverlayDrawableButton represents.
   * @param control      Control identifier for the button the InputOverlayDrawableButton represents.
   * @return An {@link InputOverlayDrawableButton} with the correct drawing bounds set.
   */
  private static InputOverlayDrawableButton initializeOverlayButton(Context context,
          int defaultResId, int pressedResId, int legacyId, int control, int role,
          OverlayLayout layout, LayoutBounds layoutBounds, float globalScale, int globalOpacity)
  {
    // Resources handle for fetching the initial Drawable resource.
    final Resources res = context.getResources();

    // Decide scale based on button ID and user preference
    float scale = 0.15f;

    if(legacyId == ButtonType.TRIGGER_L
            || legacyId == ButtonType.TRIGGER_R
            || legacyId == ButtonType.TRIGGER_L2
            || legacyId == ButtonType.TRIGGER_R2
            || legacyId == ButtonType.BUTTON_START
            || legacyId == ButtonType.BUTTON_SELECT)
      scale = 0.25f;
    else if(legacyId == ButtonType.BUTTON_TOUCH_SWITCH
            || legacyId == ButtonType.BUTTON_PS
            || legacyId == ButtonType.BUTTON_TOUCH_HIDE)
      scale = 0.11f;

    scale *= globalScale * layout.scaleFor(legacyId);

    // Initialize the InputOverlayDrawableButton.
    final Bitmap defaultStateBitmap =
            resizeBitmap(context, BitmapFactory.decodeResource(res, defaultResId), scale);
    final Bitmap pressedStateBitmap =
            resizeBitmap(context, BitmapFactory.decodeResource(res, pressedResId), scale);
    final InputOverlayDrawableButton overlayDrawable =
            new InputOverlayDrawableButton(res, defaultStateBitmap, pressedStateBitmap, legacyId,
                    control, role);

    OverlayPosition position = layout.positionFor(legacyId);
    if (position == null)
      position = new OverlayPosition(0f, 0f, 1f);
    int drawableX = Math.round(position.getNormalizedX() * layoutBounds.width);
    int drawableY = Math.round(position.getNormalizedY() * layoutBounds.height);

    int width = overlayDrawable.getWidth();
    int height = overlayDrawable.getHeight();

    // Now set the bounds for the InputOverlayDrawableButton.
    // This will dictate where on the screen (and the what the size) the InputOverlayDrawableButton will be.
    overlayDrawable.setBounds(drawableX, drawableY, drawableX + width, drawableY + height);

    // Need to set the image's position
    overlayDrawable.setPosition(drawableX, drawableY);
    overlayDrawable.setOpacity((int) (globalOpacity * 0.01 * 255));

    return overlayDrawable;
  }

  /**
   * Initializes an {@link InputOverlayDrawableDpad}
   *
   * @param context                   The current {@link Context}.
   * @param defaultResId              The {@link Bitmap} resource ID of the default sate.
   * @param pressedOneDirectionResId  The {@link Bitmap} resource ID of the pressed sate in one direction.
   * @param pressedTwoDirectionsResId The {@link Bitmap} resource ID of the pressed sate in two directions.
   * @param legacyId                  Legacy identifier for the up button.
   * @param upControl                 Control identifier for the up button.
   * @param downControl               Control identifier for the down button.
   * @param leftControl               Control identifier for the left button.
   * @param rightControl              Control identifier for the right button.
   * @return the initialized {@link InputOverlayDrawableDpad}
   */
  private static InputOverlayDrawableDpad initializeOverlayDpad(Context context,
          int defaultResId,
          int pressedOneDirectionResId,
          int pressedTwoDirectionsResId,
          int legacyId,
          int upControl,
          int downControl,
          int leftControl,
          int rightControl,
          OverlayLayout layout,
          LayoutBounds layoutBounds,
          float globalScale,
          int globalOpacity)
  {
    // Resources handle for fetching the initial Drawable resource.
    final Resources res = context.getResources();

    // Decide scale based on button ID and user preference
    float scale = 0.35f;

    scale *= globalScale * layout.scaleFor(legacyId);

    // Initialize the InputOverlayDrawableDpad.
    final Bitmap defaultStateBitmap =
            resizeBitmap(context, BitmapFactory.decodeResource(res, defaultResId), scale);
    final Bitmap pressedOneDirectionStateBitmap =
            resizeBitmap(context, BitmapFactory.decodeResource(res, pressedOneDirectionResId),
                    scale);
    final Bitmap pressedTwoDirectionsStateBitmap =
            resizeBitmap(context, BitmapFactory.decodeResource(res, pressedTwoDirectionsResId),
                    scale);
    final InputOverlayDrawableDpad overlayDrawable =
            new InputOverlayDrawableDpad(res, defaultStateBitmap,
                    pressedOneDirectionStateBitmap, pressedTwoDirectionsStateBitmap,
                    legacyId, upControl, downControl, leftControl, rightControl);

    OverlayPosition position = layout.positionFor(legacyId);
    if (position == null)
      position = new OverlayPosition(0f, 0f, 1f);
    int drawableX = Math.round(position.getNormalizedX() * layoutBounds.width);
    int drawableY = Math.round(position.getNormalizedY() * layoutBounds.height);

    int width = overlayDrawable.getWidth();
    int height = overlayDrawable.getHeight();

    // Now set the bounds for the InputOverlayDrawableDpad.
    // This will dictate where on the screen (and the what the size) the InputOverlayDrawableDpad will be.
    overlayDrawable.setBounds(drawableX, drawableY, drawableX + width, drawableY + height);

    // Need to set the image's position
    overlayDrawable.setPosition(drawableX, drawableY);
    overlayDrawable.setOpacity((int) (globalOpacity * 0.01 * 255));

    return overlayDrawable;
  }

  /**
   * Initializes an {@link InputOverlayDrawableJoystick}
   *
   * @param context         The current {@link Context}
   * @param resOuter        Resource ID for the outer image of the joystick (the static image that shows the circular bounds).
   * @param defaultResInner Resource ID for the default inner image of the joystick (the one you actually move around).
   * @param pressedResInner Resource ID for the pressed inner image of the joystick.
   * @param legacyId        Legacy identifier (ButtonType) for which joystick this is.
   * @param xControl        Control identifier for the X axis.
   * @param yControl        Control identifier for the Y axis.
   * @return the initialized {@link InputOverlayDrawableJoystick}.
   */
  private static InputOverlayDrawableJoystick initializeOverlayJoystick(Context context,
          int resOuter, int defaultResInner, int pressedResInner, int legacyId, int xControl,
          int yControl, OverlayLayout layout, LayoutBounds layoutBounds, float globalScale,
          int globalOpacity)
  {
    // Resources handle for fetching the initial Drawable resource.
    final Resources res = context.getResources();

    // Decide scale based on user preference
    float scale = 0.275f;
    scale *= globalScale * layout.scaleFor(legacyId);

    // Initialize the InputOverlayDrawableJoystick.
    final Bitmap bitmapOuter =
            resizeBitmap(context, BitmapFactory.decodeResource(res, resOuter), scale);
    final Bitmap bitmapInnerDefault = BitmapFactory.decodeResource(res, defaultResInner);
    final Bitmap bitmapInnerPressed = BitmapFactory.decodeResource(res, pressedResInner);

    OverlayPosition position = layout.positionFor(legacyId);
    if (position == null)
      position = new OverlayPosition(0f, 0f, 1f);
    int drawableX = Math.round(position.getNormalizedX() * layoutBounds.width);
    int drawableY = Math.round(position.getNormalizedY() * layoutBounds.height);

    // Decide inner scale based on joystick ID
    float innerScale = 1.375f;

    // Now set the bounds for the InputOverlayDrawableJoystick.
    // This will dictate where on the screen (and the what the size) the InputOverlayDrawableJoystick will be.
    int outerSize = bitmapOuter.getWidth();
    Rect outerRect = new Rect(drawableX, drawableY, drawableX + outerSize, drawableY + outerSize);
    Rect innerRect = new Rect(0, 0, (int) (outerSize / innerScale), (int) (outerSize / innerScale));

    // Send the drawableId to the joystick so it can be referenced when saving control position.
    final InputOverlayDrawableJoystick overlayDrawable =
            new InputOverlayDrawableJoystick(res, bitmapOuter, bitmapInnerDefault,
                    bitmapInnerPressed, outerRect, innerRect, legacyId, xControl, yControl);

    // Need to set the image's position
    overlayDrawable.setPosition(drawableX, drawableY);
    overlayDrawable.setOpacity((int) (globalOpacity * 0.01 * 255));

    return overlayDrawable;
  }

  public void setIsInEditMode(boolean isInEditMode)
  {
    boolean wasInEditMode = mIsInEditMode;
    mIsInEditMode = isInEditMode;
    if (mIsInEditMode) {
      mHideOverlayButtons = false;
      mShowingOverlay = true;
      if (!wasInEditMode)
        clearSelectedControl();
    } else {
      resetConfiguredControlState();
      clearSelectedControl();
    }
  }

  public boolean isInEditMode()
  {
    return mIsInEditMode;
  }

  public void setAutoHideEnabled(boolean autoHideEnabled)
  {
    mAutoHideEnabled = autoHideEnabled;
    if(!mAutoHideEnabled){
      mShowingOverlay = true;
      invalidate();
    } else {
      resetHideTimer();
    }
  }

  public void setAllowVirtualController(boolean allowVirtualController)
  {
    if(mAllowVirtualController == allowVirtualController)
      return;

    mAllowVirtualController = allowVirtualController;
    updateVirtualControllerState();
  }

  public void setLayout(OverlayLayout layout)
  {
    setLayout(layout, true);
  }

  public OverlayLayout captureLayout()
  {
    return mLayout.normalized();
  }

  public void refreshOverlayScope(String scopeId)
  {
    boolean allowGameOverride = OverlayStore.hasGameOverride(getContext(), scopeId);
    OverlayState state = OverlayStore.resolveState(getContext(), scopeId, allowGameOverride);
    applyResolvedState(state, true);
  }

  public void rebindController()
  {
    releaseAllInputs();
    detachVirtualController();
    updateVirtualControllerState();
  }

  private void updateVirtualControllerState()
  {
    boolean shouldAttach = mAllowVirtualController && mOverlayMask != 0 && getWindowToken() != null;
    if (shouldAttach == mControllerAttached)
      return;

    if (shouldAttach) {
      attachController();
      mControllerAttached = true;
    } else {
      detachVirtualController();
    }
  }

  private void detachVirtualController()
  {
    detachController();
    mControllerAttached = false;
  }

  public native void attachController();
  public native void detachController();
  public native void setAxis(int axis, short value);
  public native void setButton(int button, boolean value);
  public native void setTouchState(boolean is_back);

  private LayoutBounds resolveLayoutBounds() {
    return resolveLayoutBounds(getWidth(), getHeight(), getContext());
  }

  private static LayoutBounds resolveLayoutBounds(int width, int height, Context context) {
    if (width <= 0 || height <= 0) {
      DisplayMetrics metrics = context.getResources().getDisplayMetrics();
      width = metrics.widthPixels;
      height = metrics.heightPixels;
    }

    return new LayoutBounds(width, height);
  }

  private void setLayout(OverlayLayout layout, boolean refresh)
  {
    OverlayLayout normalizedLayout = layout != null ? layout.normalized()
            : OverlayStore.defaultLayout(getContext());
    if (normalizedLayout.equals(mLayout))
      return;

    mLayout = normalizedLayout;

    if (refresh)
      refreshControls();
  }

  private void applyResolvedState(OverlayState state, boolean refresh)
  {
    OverlayState resolvedState = state != null ? state : OverlayStore.defaultState(getContext());
    OverlayLayout normalizedLayout = resolvedState.getLayout().normalized();
    OverlayConfig normalizedConfig = resolvedState.getConfig().normalized();
    float resolvedScale = normalizedConfig.getOverlayScale() / 100f;
    int resolvedOpacity = normalizedConfig.getOverlayOpacity();
    boolean changed = !normalizedLayout.equals(mLayout)
            || Float.compare(mScale, resolvedScale) != 0
            || mOpacity != resolvedOpacity;

    mLayout = normalizedLayout;
    mScale = resolvedScale;
    mOpacity = resolvedOpacity;

    if (refresh && changed)
      refreshControls();
  }

  private static final class LayoutBounds {
    final int width;
    final int height;

    LayoutBounds(int width, int height) {
      this.width = width;
      this.height = height;
    }
  }

  public static final class ButtonType
  {
    public static final int BUTTON_CROSS = 0;
    public static final int BUTTON_CIRCLE = 1;
    public static final int BUTTON_SQUARE = 2;
    public static final int BUTTON_TRIANGLE = 3;
    public static final int BUTTON_SELECT = 4;
    public static final int BUTTON_START = 5;
    public static final int DPAD_UP = 6;
    public static final int BUTTON_PS = 7;
    public static final int STICK_LEFT = 10;
    public static final int STICK_RIGHT = 15;
    public static final int TRIGGER_L = 20;
    public static final int TRIGGER_R = 21;
    public static final int TRIGGER_L2 = 22;
    public static final int TRIGGER_R2 = 23;
    public static final int TRIGGER_L3 = 24;
    public static final int TRIGGER_R3 = 25;
    public static final int BUTTON_TOUCH_HIDE = 1023;
    public static final int BUTTON_TOUCH_SWITCH = 1024;
  }

  // SDL values
  public static class ControlId {
    public static final int a = 0;
    public static final int b = 1;
    public static final int x = 2;
    public static final int y = 3;
    public static final int select = 4;
    public static final int guide = 5;
    public static final int start = 6;
    public static final int l1 = 9;
    public static final int r1 = 10;
    public static final int dup = 11;
    public static final int ddown = 12;
    public static final int dleft = 13;
    public static final int dright = 14;

    public static final int l3 = 7;
    public static final int r3 = 8;

    // they are axis for sdl but buttons for the ps vita
    public static final int l2 = -4;
    public static final int r2 = -5;

    // button to switch between front and back touch
    public static final int touch = 1024;

    public static final int axis_left_x = 0;
    public static final int axis_left_y = 1;
    public static final int axis_right_x = 2;
    public static final int axis_right_y = 3;
  }
}
