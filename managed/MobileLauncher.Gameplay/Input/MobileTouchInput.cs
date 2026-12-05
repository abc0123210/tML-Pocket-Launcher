using System;
using System.Collections.Generic;
using System.Reflection;
using System.Threading;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input.Touch;
using Microsoft.Xna.Framework.Input;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

// SDL can deliver both edges between FNA's state polls. Keep the press until
// a mobile UI consumer samples it, then deliver its release on the next sample.
internal static class MobileTouchInput
{
    private delegate void TouchEvent(int id, TouchLocationState state, float x, float y, float dx, float dy);
    private delegate void TouchEventHook(TouchEvent orig, int id, TouchLocationState state, float x, float y, float dx, float dy);
    private static Hook eventHook, updateHook;
    private static readonly object Sync = new();
    private static readonly SingleTouchMouse tapMouse = new();
    private static bool tapMouseEnabled;
    private static readonly Dictionary<int, Vector2> presses = new(), releases = new(), deferredReleases = new();
    private static readonly HashSet<int> invalidEdges = new(), deferredInvalidEdges = new();
    private static readonly Dictionary<int, Vector2> scratchPresses = new(), scratchReleases = new();
    private static readonly HashSet<int> scratchInvalidEdges = new();
    private static readonly Dictionary<int, TouchLocation> scratchContacts = new();
    private static readonly List<TouchLocation> scratchResult = new(8);
    private static readonly HashSet<int> scratchPresent = new();
    private static readonly List<int> scratchStaleIds = new(8);
    private static readonly TouchCollection emptyTouches = new(Array.Empty<TouchLocation>());
    private static readonly TouchLocation[][] pooledTouchArrays = new TouchLocation[17][];
    private static Func<long> hardwareMouseSeq;
    private static long lastHardwareMouseSeq = -1;
    private static int pendingEdges;
    private static TouchCollection cached;
    private static bool sampled;
    private static readonly Dictionary<int, int> contactIds = new();
    private static int nextContactId;
    internal static bool UsingTouch { get; private set; }
    internal static bool UsingKeyboardMouse { get; private set; }
    private static bool mouseBaselineReady;
    private static Point lastMousePosition;
    private static int lastScrollWheel;
    private static bool suppressMouseUntilRelease;
    private static int? hudFingerThisSample;
    private static readonly HashSet<int> keyboardFingers = new(), capturedKeyboardSample = new();
    private static Vector2 Normalized(Vector2 p) => p / new Vector2(Math.Max(1, TouchPanel.DisplayWidth), Math.Max(1, TouchPanel.DisplayHeight));

    internal static void Load()
    {
        var flags = BindingFlags.NonPublic | BindingFlags.Static;
        var onEvent = typeof(TouchPanel).GetMethod("INTERNAL_onTouchEvent", flags);
        var update = typeof(TouchPanel).GetMethod("Update", flags);
        if (onEvent == null || update == null) return;
        eventHook = new Hook(onEvent, (TouchEventHook)OnTouch);
        updateHook = new Hook(update, (Action<Action>)(orig => {
            orig();
            sampled = false;
        }));
        AppContext.SetData("MobileLauncher.KeyboardFinger", (Func<int, bool>)(id => {
            GetState();
            return capturedKeyboardSample.Contains(id);
        }));
        AppContext.SetData("MobileLauncher.FpsFinger", (Func<int?>)(() => {
            if (!MobilePerformanceHud.CanGrab) return null;
            GetState();
            return hudFingerThisSample;
        }));
    }

    internal static void Unload()
    {
        AppContext.SetData("MobileLauncher.KeyboardFinger", null);
        AppContext.SetData("MobileLauncher.FpsFinger", null);
        hardwareMouseSeq = null;
        lastHardwareMouseSeq = -1;
        MobileTrackpad.Reset();
        updateHook?.Dispose(); eventHook?.Dispose();
        updateHook = eventHook = null;
        Reset();
    }

    internal static void Reset()
    {
        lock (Sync) {
            tapMouseEnabled = false;
            tapMouse.Reset();
            presses.Clear(); releases.Clear(); invalidEdges.Clear();
            Volatile.Write(ref pendingEdges, 0);
        }
        deferredReleases.Clear();
        deferredInvalidEdges.Clear();
        scratchPresses.Clear(); scratchReleases.Clear(); scratchInvalidEdges.Clear();
        scratchContacts.Clear(); scratchResult.Clear(); scratchPresent.Clear(); scratchStaleIds.Clear();
        contactIds.Clear(); nextContactId = 0; UsingTouch = false;
        SetKeyboardMouseActive(false);
        mouseBaselineReady = false;
        lastHardwareMouseSeq = -1;
        suppressMouseUntilRelease = false;
        hudFingerThisSample = null;
        keyboardFingers.Clear();
        capturedKeyboardSample.Clear();
        MobileKeyboardButton.Clear();
        MobilePerformanceHud.ClearBounds();
        sampled = false; cached = default;
    }

    private static void OnTouch(TouchEvent orig, int id, TouchLocationState state, float x, float y, float dx, float dy)
    {
        orig(id, state, x, y, dx, dy);
        lock (Sync) {
            var position = new Vector2(MathF.Round(x * TouchPanel.DisplayWidth), MathF.Round(y * TouchPanel.DisplayHeight));
            if (tapMouseEnabled && Main.hasFocus) {
                bool reserved = state == TouchLocationState.Pressed &&
                    (MobileKeyboardButton.Hit(new Vector2(x, y)) ||
                     MobilePerformanceHud.CanGrab && MobilePerformanceHud.Drag.Hit(new Vector2(x, y)) ||
                     MobileJoystickInput.StartsOnDirectControl(new TouchLocation(id, state, position)));
                tapMouse.Record(id, state, position, reserved);
            }
            if (state == TouchLocationState.Pressed) {
                // Keep a bounded buffer even when mobile controls are disabled.
                if (presses.Count >= 32) { presses.Clear(); releases.Clear(); }
                presses[id] = position;
                releases.Remove(id);
                invalidEdges.Remove(id);
            }
            else if (state is TouchLocationState.Released or TouchLocationState.Invalid) {
                releases[id] = position;
                if (state == TouchLocationState.Invalid) invalidEdges.Add(id);
            }
            Volatile.Write(ref pendingEdges, 1);
        }
    }

    internal static (Vector2 Position, bool Pressed)? SampleTapMouse(bool enabled)
    {
        if (!enabled && !tapMouseEnabled) return null;
        lock (Sync) {
            enabled &= eventHook != null;
            if (enabled != tapMouseEnabled) {
                var mouse = Mouse.GetState();
                tapMouse.Reset(new Vector2(mouse.X, mouse.Y));
                tapMouseEnabled = enabled;
            }
            return tapMouseEnabled ? tapMouse.Sample() : null;
        }
    }

    internal static TouchCollection GetState()
    {
        if (eventHook == null) return NormalizeContacts(TouchPanel.GetState());
        if (sampled) return cached;

        bool hasPending = Volatile.Read(ref pendingEdges) != 0;
        scratchPresses.Clear();
        scratchReleases.Clear();
        scratchInvalidEdges.Clear();
        if (hasPending) {
            lock (Sync) {
                foreach (var kv in presses) scratchPresses[kv.Key] = kv.Value;
                foreach (var kv in releases) scratchReleases[kv.Key] = kv.Value;
                foreach (int id in invalidEdges) scratchInvalidEdges.Add(id);
                presses.Clear(); releases.Clear(); invalidEdges.Clear();
                Volatile.Write(ref pendingEdges, 0);
            }
        }

        TouchCollection raw = TouchPanel.GetState();
        if (raw.Count == 0 && scratchPresses.Count == 0 && scratchReleases.Count == 0 && deferredReleases.Count == 0) {
            cached = NormalizeContacts(emptyTouches);
            sampled = true;
            return cached;
        }

        scratchContacts.Clear();
        foreach (var touch in raw) scratchContacts[touch.Id] = touch;
        foreach (var release in deferredReleases)
            if (!scratchPresses.ContainsKey(release.Key)) scratchContacts[release.Key] = new(release.Key, deferredInvalidEdges.Contains(release.Key) ? TouchLocationState.Invalid : TouchLocationState.Released, release.Value);
        deferredReleases.Clear();
        deferredInvalidEdges.Clear();
        foreach (var release in scratchReleases)
            if (!scratchPresses.ContainsKey(release.Key)) scratchContacts[release.Key] = new(release.Key, scratchInvalidEdges.Contains(release.Key) ? TouchLocationState.Invalid : TouchLocationState.Released, release.Value);
        foreach (var press in scratchPresses) {
            // SDL can reuse the same finger ID immediately after a short tap. Give each
            // real down edge a distinct logical contact even on adjacent state samples.
            contactIds.Remove(press.Key);
            // A sampled finger can already be outside the source slot after a fast drag.
            // Route inventory presses from the recorded down edge and releases from their own edge.
            bool startsOnHud = MobilePerformanceHud.CanGrab && MobilePerformanceHud.Drag.Hit(Normalized(press.Value));
            var position = !Main.playerInventory && !startsOnHud && !MobileTrackpad.Enabled && scratchContacts.TryGetValue(press.Key, out var touch) && touch.State is TouchLocationState.Pressed or TouchLocationState.Moved
                ? touch.Position : press.Value;
            scratchContacts[press.Key] = new(press.Key, TouchLocationState.Pressed, position);
            if (scratchReleases.TryGetValue(press.Key, out var end)) {
                deferredReleases[press.Key] = end;
                if (scratchInvalidEdges.Contains(press.Key)) deferredInvalidEdges.Add(press.Key);
            }
        }

        cached = NormalizeContactsFromDictionary(scratchContacts);
        sampled = true;
        return cached;
    }

    // SDL finger IDs are signed 64-bit values; launchers can truncate them to
    // negative ints. UI consumers reserve negative IDs for mouse/no contact.
    private static TouchCollection NormalizeContacts(TouchCollection touches)
    {
        scratchResult.Clear();
        scratchPresent.Clear();
        hudFingerThisSample = null;
        capturedKeyboardSample.Clear();
        foreach (var touch in touches) {
            ProcessContact(touch);
        }
        return FinalizeNormalizedContacts();
    }

    private static TouchCollection NormalizeContactsFromDictionary(Dictionary<int, TouchLocation> contacts)
    {
        scratchResult.Clear();
        scratchPresent.Clear();
        hudFingerThisSample = null;
        capturedKeyboardSample.Clear();
        foreach (var touch in contacts.Values) {
            ProcessContact(touch);
        }
        return FinalizeNormalizedContacts();
    }

    private static void ProcessContact(TouchLocation touch)
    {
        if (touch.State == TouchLocationState.Invalid) return;
        scratchPresent.Add(touch.Id);
        if (touch.State == TouchLocationState.Pressed) MobileTextInputSystem.PointerPressed();
        if (touch.State == TouchLocationState.Pressed && Main.hasFocus && MobileKeyboardButton.Hit(Normalized(touch.Position))
            && keyboardFingers.Add(touch.Id)) MobileTextInputSystem.ShowKeyboard();
        if (keyboardFingers.Contains(touch.Id)) {
            capturedKeyboardSample.Add(touch.Id);
            if (touch.State == TouchLocationState.Released) keyboardFingers.Remove(touch.Id);
            return;
        }
        if (MobilePerformanceHud.Drag.Consume(touch.Id, touch.State, Normalized(touch.Position), Main.hasFocus && MobilePerformanceHud.CanGrab)) {
            hudFingerThisSample = touch.Id;
            return;
        }
        if (!contactIds.TryGetValue(touch.Id, out int id)) {
            id = nextContactId = nextContactId == int.MaxValue ? 1 : nextContactId + 1;
            contactIds[touch.Id] = id;
        }
        scratchResult.Add(new TouchLocation(id, touch.State, touch.Position));
    }

    private static TouchCollection FinalizeNormalizedContacts()
    {
        if (MobilePerformanceHud.Drag.Finger is int owner && !scratchPresent.Contains(owner)) MobilePerformanceHud.Drag.End();
        if (keyboardFingers.Count > 0) keyboardFingers.IntersectWith(scratchPresent);
        if (contactIds.Count > 0) {
            scratchStaleIds.Clear();
            foreach (int id in contactIds.Keys)
                if (!scratchPresent.Contains(id)) scratchStaleIds.Add(id);
            for (int i = 0; i < scratchStaleIds.Count; i++) contactIds.Remove(scratchStaleIds[i]);
        }
        bool hardwareMouseEvent = false;
        hardwareMouseSeq ??= AppContext.GetData("MobileLauncher.HardwareMouseSeq") as Func<long>;
        if (hardwareMouseSeq != null) {
            long seq = hardwareMouseSeq();
            if (lastHardwareMouseSeq < 0) {
                lastHardwareMouseSeq = seq;
            } else {
                hardwareMouseEvent = !MobileTrackpad.Enabled && seq != lastHardwareMouseSeq;
                lastHardwareMouseSeq = seq;
            }
        } else {
            var mouse = PlayerInput.MouseInfo;
            Point mousePosition = new(mouse.X, mouse.Y);
            if (!mouseBaselineReady) {
                mouseBaselineReady = true;
            } else if (!MobileTrackpad.Enabled) {
                hardwareMouseEvent = mousePosition != lastMousePosition
                    || mouse.RightButton == ButtonState.Pressed
                    || mouse.MiddleButton == ButtonState.Pressed
                    || mouse.XButton1 == ButtonState.Pressed
                    || mouse.XButton2 == ButtonState.Pressed
                    || mouse.ScrollWheelValue != lastScrollWheel
                    || (!UsingTouch && mouse.LeftButton == ButtonState.Pressed);
            }
            lastMousePosition = mousePosition;
            lastScrollWheel = mouse.ScrollWheelValue;
        }
        bool physicalKeyEvent = Main.hasFocus && MobileKeyboardBindings.HasPhysicalKeyDown();
        if (scratchResult.Count > 0) {
            UsingTouch = true;
            SetKeyboardMouseActive(false);
        } else if (PlayerInput.UsingGamepad) {
            UsingTouch = false;
            SetKeyboardMouseActive(false);
        } else if (hardwareMouseEvent || physicalKeyEvent) {
            UsingTouch = false;
            SetKeyboardMouseActive(true);
        }
        int count = scratchResult.Count;
        if (count == 0) return emptyTouches;
        TouchLocation[] buffer;
        if (count < pooledTouchArrays.Length) {
            buffer = pooledTouchArrays[count] ??= new TouchLocation[count];
            scratchResult.CopyTo(buffer);
        } else {
            buffer = scratchResult.ToArray();
        }
        return new TouchCollection(buffer);
    }

    internal static void RefreshInputMode()
    {
        if (Main.hasFocus) GetState();
    }

    internal static void SyncCursorSwitch()
    {
        bool show = UsingKeyboardMouse || MobileJoystickConfig.Instance?.ShowMouseCursor == true;
        AppContext.SetSwitch("MobileLauncher.ShowMouseCursor", show);
    }

    private static void SetKeyboardMouseActive(bool active)
    {
        if (UsingKeyboardMouse == active) return;
        UsingKeyboardMouse = active;
        SyncCursorSwitch();
    }

    internal static bool ReadUiPointer(ref int id, ref Vector2 position, out bool cancelled)
    {
        cancelled = !Main.hasFocus;
        if (cancelled) { id = -1; return false; }
        if (MobileTrackpad.Enabled && !MobileMenuSystem.UsesDirectEditorTouch) {
            id = -1;
            suppressMouseUntilRelease = false;
            return MobileTrackpad.ReadPointer(ref position);
        }
        TouchCollection touches = GetState();
        if (touches.Count > 0) suppressMouseUntilRelease = true;
        bool captured = id >= 0;
        if (!captured) foreach (var touch in touches) {
            if (touch.State is not (TouchLocationState.Pressed or TouchLocationState.Moved)) continue;
            id = touch.Id;
            captured = true;
            break;
        }
        if (captured) {
            foreach (var touch in touches) {
                if (touch.Id != id) continue;
                int width = TouchPanel.DisplayWidth > 0 ? TouchPanel.DisplayWidth : PlayerInput.RealScreenWidth;
                int height = TouchPanel.DisplayHeight > 0 ? TouchPanel.DisplayHeight : PlayerInput.RealScreenHeight;
                position = new Vector2(touch.Position.X * PlayerInput.RealScreenWidth / Math.Max(1, width),
                    touch.Position.Y * PlayerInput.RealScreenHeight / Math.Max(1, height));
                bool down = touch.State is TouchLocationState.Pressed or TouchLocationState.Moved;
                cancelled = touch.State == TouchLocationState.Invalid;
                if (!down) id = -1;
                return down;
            }
            id = -1;
            cancelled = true;
            return false;
        }
        // Do not turn the launcher's lingering emulated mouse hold into a
        // second UI press after the touch release has already been consumed.
        if (touches.Count > 0) return false;
        var mouse = PlayerInput.MouseInfo;
        if (mouse.LeftButton == ButtonState.Released) suppressMouseUntilRelease = false;
        if (suppressMouseUntilRelease) return false;
        position = new Vector2(mouse.X, mouse.Y) * PlayerInput.RawMouseScale;
        return mouse.LeftButton == ButtonState.Pressed;
    }

    internal static TouchCollection GetMenuContacts() => MobileTrackpad.Enabled ? MobileTrackpad.EmptyContacts : GetState();
}
