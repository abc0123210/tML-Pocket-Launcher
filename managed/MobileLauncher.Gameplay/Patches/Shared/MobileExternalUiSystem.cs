using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.UI;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem : MobileSystem
{
	private const BindingFlags Flags = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static;

	internal static bool BlocksInventory(Vector2 point) => MobileCalamityUiSystem.HitsDifficulty(point)
		|| MobileInventorySystem.FargoNativeHit(point) || BrowserElement(point) != null || HitsForeignInterface(point);

	public override void Load()
	{
		if (Main.dedServ) return;
		On_UserInterface.Update += UpdateExternalInterface;
		LoadForeignInterfaces();
	}

	public override void PostUpdateInput()
	{
		if (Main.dedServ) return;
		UpdateForeignTouchScroll();
		DismissBoundMasterControlHint();
		UpdateHeroSearchFocus();
	}

	public override void PostSetupContent()
	{
		if (Main.dedServ) return;
		FindForeignPanelTypes();
		LoadRecipeBrowser();
	}

	// All optional mods have created their UI by this stage, regardless of
	// PostSetupContent ordering. Drawing and hit tests share the real UIElement.
	public override void PostAddRecipes()
	{
		RegisterBrowserLayout();
		RegisterBossLogButton();
	}

	private static void UpdateExternalInterface(On_UserInterface.orig_Update orig, UserInterface self, GameTime time)
	{
		if (Main.ingameOptionsWindow && IsForeignState(self.CurrentState) && MobileMenuSystem.DrawingEditorScene) return;
		if (SuspendBrowserInput(self)) return;
		orig(self, time);
	}

	private static Rectangle PanelBounds(UIElement panel)
	{
		if (panel == null) return Rectangle.Empty;
		CalculatedStyle bounds = panel.GetOuterDimensions();
		float scale = Main.UIScale;
		int x = (int)MathF.Floor(bounds.X * scale), y = (int)MathF.Floor(bounds.Y * scale);
		return new Rectangle(x, y, (int)MathF.Ceiling((bounds.X + bounds.Width) * scale) - x,
			(int)MathF.Ceiling((bounds.Y + bounds.Height) * scale) - y);
	}

	public override void Unload()
	{
		ResetForeignTouchScroll();
		if (!Main.dedServ) On_UserInterface.Update -= UpdateExternalInterface;
		UnloadRecipeBrowser();
		UnloadMagicStorage();
		UnloadForeignInterfaces();
	}
}
