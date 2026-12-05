using System.Linq;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class ImproveGameKeybinds
{
    private const string MasterControl = "ImproveGame/MasterControl";

    internal static bool HasTouchMasterControl(MobileCustomPreset preset)
    {
        if (preset?.Controls == null) return false;
        foreach (var control in preset.Controls) {
            var launcher = control.Launcher;
            if (launcher != null) {
                if (!launcher.Flag("isVisible", true)) continue;
                if (launcher.Type == "button" && launcher.String("keycode") == "TRIGGER_" + MasterControl) return true;
                if (launcher.Type == "radialmenu" && launcher.Data["sectors"] is Newtonsoft.Json.Linq.JArray sectors) {
                    int count = (int)launcher.Number("sectorCount", 8);
                    for (int i = 0; i < sectors.Count && i < count; i++)
                        if ((string)sectors[i]?["keycode"] == "TRIGGER_" + MasterControl) return true;
                }
            } else if (control.Kind == MobileCustomControlKind.Button) {
                if (control.Action == MobileControlAction.ModKeybind && control.ModKeybind == MasterControl) return true;
            } else if (control.Kind == MobileCustomControlKind.RadialMenu && control.RadialActions != null && control.RadialModKeybinds != null) {
                for (int i = 0; i < 4 && i < control.RadialActions.Count && i < control.RadialModKeybinds.Count; i++)
                    if (control.RadialActions[i] == MobileControlAction.ModKeybind && control.RadialModKeybinds[i] == MasterControl) return true;
            }
        }
        return false;
    }

    // Slot order matches the four directions in the radial editor.
    private static readonly string[] improveGameRadial = {
        "ImproveGame/MasterControl", "ImproveGame/HugeInventory",
        "ImproveGame/BuffTracker", "ImproveGame/QuickShimmerGUI"
    };

    internal static bool CanApplyImproveGameRadial(MobileCustomControl control) =>
        control.Kind == MobileCustomControlKind.RadialMenu &&
        control.RadialActions.All(action => action == MobileControlAction.Unbound) &&
        improveGameRadial.All(PlayerInput.Triggers.Current.KeyStatus.ContainsKey);

    internal static void ApplyImproveGameRadial(MobileCustomControl control)
    {
        control.RadialActions = Enumerable.Repeat(MobileControlAction.ModKeybind, improveGameRadial.Length).ToList();
        control.RadialModKeybinds = improveGameRadial.ToList();
    }

    internal static void OnTouchPress(string binding)
    {
        if (binding == "ImproveGame/MasterControl") MobileExternalUiSystem.PinTouchMasterControl();
    }
}
