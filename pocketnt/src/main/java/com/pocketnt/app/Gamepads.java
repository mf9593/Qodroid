package com.pocketnt.app;

import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.function.Consumer;

/**
 * The game controllers of the phone, each one as an Xbox controller to Windows (kernel/src/nt/pad.cpp). A line of input has the
 * whole state of one: "j N BUTTONS LT RT LX LY RX RY", with XInput's numbers, or "j N" when it is gone.
 */
final class Gamepads implements InputManager.InputDeviceListener {
    private static final int MOST = 4;           // XInput knows no more
    private static final int LONGEST_MS = 10000;  // a program that ends does not always stop the motors first
    private static final int VIRTUAL_DEVICE = -100;

    private static final class Pad {
        final int device;
        int keys, hat;
        int leftTrigger, rightTrigger;
        final int[] stick = new int[4];
        String told = "";

        Pad(int device) {
            this.device = device;
        }
    }

    private final Pad[] pads = new Pad[MOST];
    private final InputManager input;
    private final Consumer<String> send;
    private boolean virtualOn;

    /** On the main thread, as everything here. */
    Gamepads(InputManager input, Handler main, Consumer<String> send) {
        this.input = input;
        this.send = send;
        input.registerInputDeviceListener(this, main);
        for (int id : input.getInputDeviceIds()) onInputDeviceAdded(id);
    }

    /** Connects or disconnects the on-screen virtual XInput controller. */
    void setVirtual(boolean on) {
        if (virtualOn == on) return;
        virtualOn = on;
        if (on) {
            if (find(VIRTUAL_DEVICE) >= 0) return;
            for (int i = 0; i < MOST; i++) {
                if (pads[i] != null) continue;
                pads[i] = new Pad(VIRTUAL_DEVICE);
                tell(i);
                return;
            }
        } else {
            onInputDeviceRemoved(VIRTUAL_DEVICE);
        }
    }

    /** Updates the virtual controller with XInput button bits, 0..255 triggers, and -32768..32767 stick axes. */
    void setVirtualState(int keys, int lt, int rt, int lx, int ly, int rx, int ry) {
        if (!virtualOn) setVirtual(true);
        int i = find(VIRTUAL_DEVICE);
        if (i < 0) return;
        Pad p = pads[i];
        p.keys = keys;
        p.hat = 0;
        p.leftTrigger = Math.max(0, Math.min(255, lt));
        p.rightTrigger = Math.max(0, Math.min(255, rt));
        p.stick[0] = Math.max(-32768, Math.min(32767, lx));
        p.stick[1] = Math.max(-32768, Math.min(32767, ly));
        p.stick[2] = Math.max(-32768, Math.min(32767, rx));
        p.stick[3] = Math.max(-32768, Math.min(32767, ry));
        tell(i);
    }

    static boolean is(InputDevice d) {
        if (d == null || d.isVirtual() || !d.supportsSource(InputDevice.SOURCE_JOYSTICK)) return false;
        return d.supportsSource(InputDevice.SOURCE_GAMEPAD) && d.hasKeys(KeyEvent.KEYCODE_BUTTON_A)[0];
    }

    /** A new session knows of none. */
    void tellAll() {
        for (int i = 0; i < MOST; i++) {
            if (pads[i] == null) continue;
            pads[i].told = "";
            tell(i);
        }
    }

    /** What is held down is let go: the user is somewhere else now. */
    void release() {
        for (int i = 0; i < MOST; i++) {
            if (pads[i] == null) continue;
            pads[i] = new Pad(pads[i].device);
            tell(i);
            rumble(i, 0, 0);
        }
    }

    boolean key(KeyEvent e) {
        int i = find(e.getDeviceId());
        if (i < 0) return false;
        int bit = button(e.getKeyCode());
        Pad p = pads[i];
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        InputDevice d = e.getDevice();
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_L2) {
            if (d == null || !has(d, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)) p.leftTrigger = down ? 255 : 0;
        } else if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_R2) {
            if (d == null || !has(d, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)) p.rightTrigger = down ? 255 : 0;
        } else if (bit == 0) {
            return false;
        } else {
            p.keys = down ? p.keys | bit : p.keys & ~bit;
        }
        tell(i);
        return true;
    }

    boolean motion(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
        int i = find(e.getDeviceId());
        InputDevice d = e.getDevice();
        if (i < 0 || d == null) return false;
        Pad p = pads[i];
        float x = e.getAxisValue(MotionEvent.AXIS_HAT_X), y = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        p.hat = (y < -0.5f ? 1 : 0) | (y > 0.5f ? 2 : 0) | (x < -0.5f ? 4 : 0) | (x > 0.5f ? 8 : 0);
        boolean z = has(d, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ);
        p.stick[0] = stick(e.getAxisValue(MotionEvent.AXIS_X));
        p.stick[1] = stick(-e.getAxisValue(MotionEvent.AXIS_Y));
        p.stick[2] = stick(e.getAxisValue(z ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX));
        p.stick[3] = stick(-e.getAxisValue(z ? MotionEvent.AXIS_RZ : MotionEvent.AXIS_RY));
        if (has(d, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE))
            p.leftTrigger = trigger(e, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE);
        if (has(d, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS))
            p.rightTrigger = trigger(e, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
        tell(i);
        return true;
    }

    /** From Windows: how strong the heavy motor of a controller turns and how strong the light one, 0 to 255. */
    void rumble(int i, int strong, int weak) {
        if (i < 0 || i >= MOST || pads[i] == null || pads[i].device == VIRTUAL_DEVICE) return;
        InputDevice d = input.getInputDevice(pads[i].device);
        if (d == null) return;
        if (Older.shake(d, strong, weak, LONGEST_MS)) return;
        Vibrator v = d.getVibrator();
        if (!v.hasVibrator()) return;
        int most = Math.max(strong, weak);
        if (most == 0) v.cancel();
        else v.vibrate(VibrationEffect.createOneShot(LONGEST_MS, most));
    }

    @Override
    public void onInputDeviceAdded(int id) {
        if (find(id) >= 0 || !is(input.getInputDevice(id))) return;
        for (int i = 0; i < MOST; i++) {
            if (pads[i] != null) continue;
            pads[i] = new Pad(id);
            tell(i);
            return;
        }
    }

    @Override
    public void onInputDeviceRemoved(int id) {
        int i = find(id);
        if (i < 0) return;
        pads[i] = null;
        send.accept("j " + i);
    }

    @Override
    public void onInputDeviceChanged(int id) {
        if (find(id) < 0) onInputDeviceAdded(id);
        else if (!is(input.getInputDevice(id))) onInputDeviceRemoved(id);
    }

    private int find(int device) {
        for (int i = 0; i < MOST; i++) if (pads[i] != null && pads[i].device == device) return i;
        return -1;
    }

    private void tell(int i) {
        Pad p = pads[i];
        String line = "j " + i + " " + (p.keys | p.hat) + " " + p.leftTrigger + " " + p.rightTrigger + " " + p.stick[0] + " " + p.stick[1]
                + " " + p.stick[2] + " " + p.stick[3];
        if (line.equals(p.told)) return;
        p.told = line;
        send.accept(line);
    }

    private static boolean has(InputDevice d, int one, int other) {
        return d.getMotionRange(one, InputDevice.SOURCE_JOYSTICK) != null || d.getMotionRange(other, InputDevice.SOURCE_JOYSTICK) != null;
    }

    private static int stick(float v) {
        return Math.max(-32768, Math.min(32767, Math.round(v < 0 ? v * 32768 : v * 32767)));
    }

    private static int trigger(MotionEvent e, int one, int other) {
        return Math.max(0, Math.min(255, Math.round(Math.max(e.getAxisValue(one), e.getAxisValue(other)) * 255)));
    }

    private static int button(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP: return 0x1;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x2;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x4;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x8;
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MENU: return 0x10;
            case KeyEvent.KEYCODE_BUTTON_SELECT: case KeyEvent.KEYCODE_BACK: return 0x20;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 0x40;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 0x80;
            case KeyEvent.KEYCODE_BUTTON_L1: return 0x100;
            case KeyEvent.KEYCODE_BUTTON_R1: return 0x200;
            case KeyEvent.KEYCODE_BUTTON_MODE: return 0x400;
            case KeyEvent.KEYCODE_BUTTON_A: return 0x1000;
            case KeyEvent.KEYCODE_BUTTON_B: return 0x2000;
            case KeyEvent.KEYCODE_BUTTON_X: return 0x4000;
            case KeyEvent.KEYCODE_BUTTON_Y: return 0x8000;
            default: return 0;
        }
    }
}
