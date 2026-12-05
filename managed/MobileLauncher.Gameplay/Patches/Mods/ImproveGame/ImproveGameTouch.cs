using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input.Touch;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
    private static Hook improveTouchHook;
    private static int improveFinger = -1;
    private static Vector2 improvePointer;

    private static void LoadImproveTouch(Assembly assembly)
    {
        var update = assembly.GetType("ImproveGame.UIFramework.EventTriggerManager")
            ?.GetMethod("UpdateUI", new[] { typeof(GameTime) });
        if (update?.IsStatic != true || update.ReturnType != typeof(void)) return;
        improveTouchHook = new Hook(update, (Action<Action<GameTime>, GameTime>)UpdateImproveTouch);
    }

    private static void UpdateImproveTouch(Action<GameTime> next, GameTime time)
    {
        if (!Main.hasFocus || Main.gameMenu || Main.mapFullscreen || Main.ingameOptionsWindow || Main.inFancyUI
            || MobileChatSystem.IsOpen || MobileTrackpad.Enabled || PlayerInput.UsingGamepad
            || MobileJoystickConfig.Instance is not { EnableMobileControls: true, EnableTouchInput: true }
            || !TryReadImprovePointer(out bool down)) {
            improveFinger = -1;
            next(time);
            return;
        }

        // ImproveGame samples these three fields and computes its own edges. Give its
        // dispatcher one pointer for the gesture, even if the press opens another panel.
        int x = Main.mouseX, y = Main.mouseY;
        bool left = Main.mouseLeft;
        try {
            Main.mouseX = (int)improvePointer.X;
            Main.mouseY = (int)improvePointer.Y;
            Main.mouseLeft = down;
            next(time);
        }
        finally {
            Main.mouseX = x;
            Main.mouseY = y;
            Main.mouseLeft = left;
        }
    }

    private static bool TryReadImprovePointer(out bool down)
    {
        down = false;
        if (improveFinger < 0 && drawingImprovePanels.Count == 0 && visibleImprovePanels.Count == 0) return false;
        var touches = MobileTouchInput.GetState();
        foreach (var touch in touches) {
            var point = MobileJoystickInput.ScaleTouchPosition(touch.Position);
            if (improveFinger < 0) {
                if (touch.State != TouchLocationState.Pressed || MobileInventorySystem.OwnsContact(touch.Id)
                    || MobileJoystickInput.ContactBelongsToControl(new MobileTouchContact(touch.Id, point, touch.State))
                    || !(HitsImprovePanel(drawingImprovePanels, point) || HitsImprovePanel(visibleImprovePanels, point))) continue;
                improveFinger = touch.Id;
            }
            if (touch.Id != improveFinger) continue;
            improvePointer = point / Main.UIScale;
            down = touch.State is TouchLocationState.Pressed or TouchLocationState.Moved;
            if (!down) improveFinger = -1;
            return true;
        }
        if (improveFinger < 0) return false;
        // A cancelled contact may disappear without a Released sample. Release off-panel.
        improvePointer = new Vector2(-1, -1);
        improveFinger = -1;
        return true;
    }
}
