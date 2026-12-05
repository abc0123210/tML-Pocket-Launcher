using System;
using System.Collections;
using System.Reflection;
using System.Runtime.InteropServices;
using Terraria;
using Terraria.ModLoader;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
    private static FieldInfo heroRoot, heroChildren, heroSearch;
    private static PropertyInfo heroFocused;
    private static EventInfo heroClick;
    private static object heroField;
    private static uint heroRetry;

    private static void LoadHeroSearchFocus(Mod hero)
    {
        var view = hero.Code.GetType("HEROsMod.UIKit.UIView");
        var box = hero.Code.GetType("HEROsMod.UIKit.UITextbox");
        heroRoot = hero.Code.GetType("HEROsMod.UIKit.MasterView")?.GetField("masterView", Flags);
        heroChildren = view?.GetField("children");
        heroSearch = hero.Code.GetType("HEROsMod.UIKit.UIComponents.ItemBrowser")?.GetField("SearchBox");
        heroFocused = box?.GetProperty("HadFocus");
        heroClick = view?.GetEvent("onLeftClick");
        if (heroChildren == null || heroSearch == null || heroFocused?.PropertyType != typeof(bool) || heroClick?.EventHandlerType != typeof(EventHandler)) heroRoot = null;
    }

    private static void UpdateHeroSearchFocus()
    {
        if (heroField != null || heroRoot == null || Main.gameMenu || heroRetry++ % 15 != 0) return;
        var field = FindHeroSearch(heroRoot.GetValue(null));
        if (field == null) return;
        heroClick.AddEventHandler(field, (EventHandler)HeroSearchClicked);
        heroField = field;
        MobileControlsSession.Logger.Info("HERO item search click handler attached");
    }

    private static object FindHeroSearch(object view)
    {
        if (view == null) return null;
        if (heroSearch.DeclaringType.IsInstanceOfType(view)) return heroSearch.GetValue(view);
        if (heroChildren.GetValue(view) is IEnumerable children)
            foreach (var child in children) if (FindHeroSearch(child) is object field) return field;
        return null;
    }

    private static void HeroSearchClicked(object sender, EventArgs args)
    {
        if (!ReferenceEquals(sender, heroField) || heroFocused.GetValue(sender) is not true || !Main.hasFocus || !MobileTextInputSystem.AutoImeEnabled || MobileJoystickConfig.Instance?.EnableMobileControls != true) return;
        MobileTextInputSystem.FocusNativeField(default);
    }

    private static void UnbindHeroSearch()
    {
        if (heroField != null) heroClick.RemoveEventHandler(heroField, (EventHandler)HeroSearchClicked);
        heroField = null;
        heroRoot = heroChildren = heroSearch = null;
        heroClick = null;
        heroFocused = null;
        heroRetry = 0;
    }
}
