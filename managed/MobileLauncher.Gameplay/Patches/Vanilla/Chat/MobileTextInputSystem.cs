using System;
using System.Globalization;
using MonoMod.RuntimeDetour;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input;
using ReLogic.Localization.IME;
using ReLogic.OS;
using Terraria;
using Terraria.GameContent.UI.States;
using Terraria.GameInput;
using Terraria.ModLoader;
using Terraria.UI.Chat;

namespace MobileJoystick;

// WritingText routes characters, but FNA must also start the platform input method.
public sealed class MobileTextInputSystem : MobileSystem
{
    private static object owner;
    private static bool started;
    private static bool manualKeyboard;
    private Hook startTextHook, stopTextHook;
    private static bool fnaField;
    [ThreadStatic] private static bool managingFna;

    [DllImport("main", EntryPoint = "tml_pocket_bridge_take_keyboard_request")]
    private static extern int TakeKeyboardRequest();
    [DllImport("main", EntryPoint = "tml_pocket_bridge_set_ime_visible")]
    private static extern int SetImeVisible(int request);

    private static bool readByField, retryOnFieldSignal, mouseDown;
    private static ulong inputFrame, lastReadFrame;
    private static bool RecentField => readByField && inputFrame - lastReadFrame <= 3;
    private static bool AutoInput => AutoImeEnabled && Main.hasFocus && MobileJoystickConfig.Instance?.EnableMobileControls == true;
    internal static readonly bool AutoImeEnabled = ReadAutoImeEnabled();
    private static bool ReadAutoImeEnabled()
    {
        string value = System.Environment.GetEnvironmentVariable("MOBILEJOYSTICK_AUTO_IME")?.Trim();
        return value != "0" && !string.Equals(value, "false", System.StringComparison.OrdinalIgnoreCase)
            && !string.Equals(value, "off", System.StringComparison.OrdinalIgnoreCase);
    }

    public override void Load()
    {
        if (!Main.dedServ) {
            On_Main.GetInputText += ReadText;
            On_Main.HandleIME += HandleIme;
            On_PlayerInput.UpdateInput += BeforeUpdateInput;
            startTextHook = new Hook(typeof(TextInputEXT).GetMethod(nameof(TextInputEXT.StartTextInput)), (Action<Action>)StartFnaInput);
            stopTextHook = new Hook(typeof(TextInputEXT).GetMethod(nameof(TextInputEXT.StopTextInput)), (Action<Action>)StopFnaInput);
        }
    }

    private static string ReadText(On_Main.orig_GetInputText orig, string oldString, bool allowMultiLine)
    {
        if (AutoInput) ObserveField();
        KeyboardState keyboard = Keyboard.GetState();
        bool control = keyboard.IsKeyDown(Keys.LeftControl) || keyboard.IsKeyDown(Keys.RightControl);
        bool alt = keyboard.IsKeyDown(Keys.LeftAlt) || keyboard.IsKeyDown(Keys.RightAlt);
        bool shift = keyboard.IsKeyDown(Keys.LeftShift) || keyboard.IsKeyDown(Keys.RightShift);
        bool shortcut = control && !alt
            || shift && (keyboard.IsKeyDown(Keys.Insert) || keyboard.IsKeyDown(Keys.Delete));
        if (MobileJoystickConfig.Instance?.EnableMobileControls != true || !Main.hasFocus
            || keyboard.IsKeyDown(Keys.Back) || shortcut)
            return orig(oldString, allowMultiLine);

        bool backspace = false;
        for (int i = 0; i < Main.keyCount; i++)
            backspace |= Main.keyInt[i] == '\b';
        if (!backspace) return orig(oldString, allowMultiLine);

        // SDL soft keys can be pressed and released within one event poll. FNA
        // still queues their text events, but vanilla only deletes held keys.
        // Replay the text in order so typing + deleting in one frame stays correct.
        StringBuilder text = new(oldString ?? "");
        int retained = 0;
        for (int i = 0; i < Main.keyCount; i++) {
            int key = Main.keyInt[i];
            if (key == '\b') {
                if (text.Length == 0) continue;
                string current = text.ToString();
                var snippets = ChatManager.ParseMessage(current, Color.White);
                int start = snippets.Count > 0 && snippets[^1].DeleteWhole
                    ? current.Length - snippets[^1].TextOriginal.Length
                    : StringInfo.ParseCombiningCharacters(current)[^1];
                text.Length = start;
            }
            else if (key >= 32 && key != 127) text.Append(Main.keyString[i]);
            else {
                // Keep Enter/Escape and other controls for the vanilla handler.
                Main.keyInt[retained] = key;
                Main.keyString[retained++] = Main.keyString[i];
            }
        }
        Main.keyCount = retained;
        return orig(text.ToString(), allowMultiLine);
    }

    // Some mod editors (e.g. ImproveGame) consume Main.keyString directly. Sample
    // their writing flag before Terraria clears it in PlayerInput.UpdateInput.
    private static void BeforeUpdateInput(On_PlayerInput.orig_UpdateInput orig)
    {
        if (AutoInput && PlayerInput.WritingText) ObserveField();
        orig();
    }

    private static void HandleIme(On_Main.orig_HandleIME orig, Main game)
    {
        if (AutoInput && PlayerInput.WritingText) ObserveField();
        // Vanilla chat also calls HandleIME while no chat is open. A mod may
        // draw its active field later in the same frame; keep its composition alive.
        if (AutoInput && !PlayerInput.WritingText && (RecentField || fnaField)) return;
        orig(game);
    }

    internal static void PointerPressed() => retryOnFieldSignal = started;

    private static void ObserveField()
    {
        lastReadFrame = inputFrame;
        readByField = true;
        if (!started || retryOnFieldSignal) OpenSession(default);
    }

    private static void StartFnaInput(Action original)
    {
        original();
        if (managingFna || !AutoInput) return;
        fnaField = true;
        if (!started || retryOnFieldSignal) OpenSession(default);
    }

    private static void StopFnaInput(Action original)
    {
        if (!managingFna && fnaField) {
            fnaField = false;
            if (owner == null && !RecentField && !HasNativeTextField) { Stop(); return; }
        }
        original();
    }

    private static void OpenSession(Rectangle bounds)
    {
        retryOnFieldSignal = false;
        if (bounds.Width > 0) TextInputEXT.SetInputRectangle(bounds);
        managingFna = true;
        try {
            var service = Platform.Get<IImeService>();
            if (!service.IsEnabled) service.Enable();
            if (!TextInputEXT.IsTextInputActive()) TextInputEXT.StartTextInput();
        }
        finally { managingFna = false; }
        // SDL can collect text while GameActivity still requires an explicit show request.
        started = SetImeVisible(2) >= 0;
    }

    internal static void Focus(object field, Rectangle bounds = default)
    {
        owner = field;
        PlayerInput.WritingText = true;
        if (!AutoImeEnabled) {
            Main.instance.HandleIME();
            Stop();
            return;
        }
        OpenSession(bounds);
    }

    internal static void FocusNativeField(Rectangle bounds)
    {
        if (!AutoInput) return;
        readByField = true;
        lastReadFrame = inputFrame;
        PlayerInput.WritingText = true;
        OpenSession(bounds);
    }

    internal static void ShowKeyboard()
    {
        // Open chat when playing without a focused text field so the IME has a recipient.
        if (owner == null && !HasNativeTextField && !RecentField && !fnaField && !PlayerInput.WritingText && !MobileExternalUiSystem.HasAnyForeignPanels
            && !Main.gameMenu && !Main.ingameOptionsWindow && !Main.inFancyUI && !Main.mapFullscreen
            && !Main.playerInventory && !Main.LocalPlayer.dead)
            Main.OpenPlayerChat();

        manualKeyboard = true;
        PlayerInput.WritingText = true;
        OpenSession(default);
    }

    private static bool HasNativeTextField => Main.drawingPlayerChat || Main.editSign || Main.editChest
        || Main.gameMenu && Main.MenuUI?.CurrentState is UIVirtualKeyboard
        || Main.inFancyUI && Main.InGameUI?.CurrentState is UIVirtualKeyboard;

    internal static void Blur(object field)
    {
        if (owner != field) return;
        owner = null;
        readByField = false;
        Stop();
    }

    private static void Stop()
    {
        if (started) {
            started = false;
            managingFna = true;
            try {
                Platform.Get<IImeService>().Disable();
                TextInputEXT.StopTextInput();
            }
            finally { managingFna = false; }
            SetImeVisible(0);
        }
        retryOnFieldSignal = false;
        manualKeyboard = false;
    }

    public override void PostUpdateInput()
    {
        if (Main.dedServ) return;
        inputFrame++;
        if (TakeKeyboardRequest() != 0 && Main.hasFocus) ShowKeyboard();
        manualKeyboard = manualKeyboard && Platform.Get<IImeService>().IsEnabled;
        bool autoKeyboard = MobileJoystickConfig.Instance?.EnableMobileControls == true && AutoImeEnabled;
        if (!autoKeyboard && !manualKeyboard) { owner = null; readByField = false; Stop(); return; }
        bool down = PlayerInput.MouseInfo.LeftButton == ButtonState.Pressed;
        if (down && !mouseDown) PointerPressed();
        mouseDown = down;
        if (Main.hasFocus && (manualKeyboard || owner != null || HasNativeTextField || RecentField || fnaField)) {
            if (!started || fnaField && retryOnFieldSignal) OpenSession(default);
            // Foreign fields own WritingText. Echoing it here would renew our own
            // observation and keep the keyboard open after their panel closes.
        }
        else {
            readByField = false;
            Stop();
        }
    }

    public override void OnWorldUnload() { owner = null; readByField = fnaField = mouseDown = false; lastReadFrame = 0; Stop(); }
    public override void Unload()
    {
        if (!Main.dedServ) {
            On_Main.GetInputText -= ReadText;
            On_Main.HandleIME -= HandleIme;
            On_PlayerInput.UpdateInput -= BeforeUpdateInput;
            OnWorldUnload();
            stopTextHook?.Dispose();
            startTextHook?.Dispose();
            stopTextHook = startTextHook = null;
        }
    }
}
