using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Newtonsoft.Json.Linq;
using Terraria;
using Terraria.GameContent;

namespace MobileJoystick;

internal static class LauncherControlArtwork
{
	private readonly record struct SurfaceKey(long RenderId, Point Size, Vector2 Dimensions, int Sector, int Count, bool Pressed);
	private sealed record Surface(Texture2D Texture, int PixelCount) { internal long LastUsed; }
	private readonly record struct ModLabelKey(string Text, int Width, int Height);
	private readonly record struct FittedModLabel(bool TwoLines, string Line1, string Line2, float Scale);
	private static readonly Dictionary<SurfaceKey, Surface> surfaces = new();
	private static readonly Dictionary<ModLabelKey, FittedModLabel> modLabelCache = new();
	private static long useCounter;
	private static int cachedPixels;
	internal static void Unload() { foreach (var surface in surfaces.Values) surface.Texture.Dispose(); surfaces.Clear(); modLabelCache.Clear(); cachedPixels = 0; }
	internal static Color ColorValue(JObject data, string key, uint fallback)
	{
		uint value = unchecked((uint)(data.Value<long?>(key) ?? fallback));
		return new Color((byte)(value >> 16), (byte)(value >> 8), (byte)value, (byte)(value >> 24));
	}
	private static Point RasterSize(Vector2 dimensions)
	{
		float ratio = Math.Min(1f, 512 / Math.Max(dimensions.X, dimensions.Y));
		return new Point(Math.Max(1, (int)(dimensions.X * ratio)), Math.Max(1, (int)(dimensions.Y * ratio)));
	}
	private static void Sprite(SpriteBatch batch, Texture2D texture, Vector2 center, Vector2 dimensions, float rotation, Color color)
		=> batch.Draw(texture, center, null, color, MathHelper.ToRadians(rotation), new Vector2(texture.Width, texture.Height) / 2,
			dimensions / new Vector2(texture.Width, texture.Height), SpriteEffects.None, 0);
	private static Surface SurfaceFor(MobileLauncherControl control, Vector2 dimensions, int sector = -1, int count = 8, bool pressed = false)
	{
		Point size = RasterSize(dimensions);
		var key = new SurfaceKey(control.RenderId, size, dimensions, sector, count, pressed);
		if (surfaces.TryGetValue(key, out Surface surface)) { surface.LastUsed = ++useCounter; return surface; }
		int width = size.X, height = size.Y;
		// Editor drags change dimensions repeatedly. Bound GPU memory for generated masks.
		while (surfaces.Count > 0 && (surfaces.Count >= 256 || cachedPixels + width * height > 16_000_000)) {
			var oldest = surfaces.MinBy(pair => pair.Value.LastUsed);
			cachedPixels -= oldest.Value.PixelCount; oldest.Value.Texture.Dispose(); surfaces.Remove(oldest.Key);
		}
		float footprint = Math.Max(dimensions.X / width, dimensions.Y / height);
		var pixels = new Color[width * height];
		for (int y = 0; y < height; y++) {
			float v = (y + .5f) / height;
			int row = y * width;
			for (int x = 0; x < width; x++) {
				Vector2 uv = new((x + .5f) / width, v);
				if (sector < 0) pixels[row + x] = RalControlStyle.Sample(control.Data, uv, dimensions, footprint, pressed);
				else if (LauncherControlBindings.Sector(uv - new Vector2(.5f), count) != sector) pixels[row + x] = Color.Transparent;
				else pixels[row + x] = Color.White * RalControlStyle.Coverage(RalControlStyle.Distance(control.Data, uv, dimensions), footprint);
			}
		}
		var texture = new Texture2D(Main.instance.GraphicsDevice, width, height); texture.SetData(pixels);
		cachedPixels += pixels.Length;
		return surfaces[key] = new Surface(texture, pixels.Length) { LastUsed = ++useCounter };
	}
	internal static void DrawSurface(SpriteBatch batch, MobileLauncherControl style, Vector2 center, float radius, Color color, bool pressed)
	{
		Vector2 size = new(radius * 2);
		Sprite(batch, SurfaceFor(style, size, pressed: pressed).Texture, center, size, 0, color);
	}

	internal static void DrawStyledStick(SpriteBatch batch, MobileLauncherControl style, Vector2 center, float radius, Vector2 offset, Color color, bool pressed)
		=> NativeControlTheme.RalJoystick(batch, center, radius, offset, color, pressed, style.Number("stickKnobSize", .36f),
			ColorValue(style.Data, "bgColor", 0xff2a2a2a), ColorValue(style.Data, "strokeColor", 0xffaaaaaa),
			style.Number("opacity", .35f), style.Number("borderOpacity", .5f), style.Number("stickOpacity", .75f),
			strokeWidth: style.Number("strokeWidth", 1.5f), baseRatio: 1f);

	internal static void DrawStyledButton(SpriteBatch batch, MobileControlButton button, Color color, bool pressed, bool live = false)
	{
		var style = button.Appearance;
		Vector2 center = button.Center;
		float radius = button.Radius;
		var grapple = MobileJoystickInput.ActiveGrapple;
		if (live && button.Action == MobileControlAction.Grapple && grapple.Active && grapple.Button.Id == button.Id) {
			DrawSurface(batch, style, center, radius * 1.3f, color, false);
			center += grapple.KnobOffset * radius;
			pressed = true;
		}
		if (live && button.Action == MobileControlAction.Interact && MobileJoystickInput.InteractHeld
			&& MobileJoystickInput.InteractButton.Equals(button) && !MobileInteractionArtwork.HasTarget) {
			DrawSurface(batch, style, center, radius * 1.4f, color, true);
			center += MobileJoystickInput.InteractKnobOffset * radius * .64f;
			radius *= .7f;
		}
		DrawSurface(batch, style, center, radius, color, pressed);
		switch (button.Action) {
			case MobileControlAction.Interact:
				if (MobileInteractionArtwork.DrawTarget(batch, center, radius * 1.35f, color)) break;
				goto case MobileControlAction.Grapple;
			case MobileControlAction.Grapple:
			case MobileControlAction.TargetLockToggle when MobileJoystickInput.TargetLockEnabled:
			case MobileControlAction.MouseMiddle:
			case MobileControlAction.MouseLeftAndRight:
				MobileControlArtwork.DrawActionIcon(batch, button.Action, center, radius * 1.35f, color);
				break;
			case MobileControlAction.QuickPotions:
				MobileControlArtwork.DrawPotionIcons(batch, center, radius, color);
				break;
			default:
				string label = button.Name ?? MobileMenuSystem.ActionLabel(button.Action);
				Label(batch, label, center, new Vector2(radius * 1.75f),
					RalControlStyle.Paint(ColorValue(style.Data, "textColor", 0xffffffff), style.Number("textOpacity", .9f)) * (color.A / 255f));
				break;
		}
	}

	internal static bool DrawModButton(SpriteBatch batch, MobileControlButton button, Color color, bool pressed)
	{
		string key = MobileModKeybinds.ButtonKey(button.Action, button.ModKeybind, button.Launcher);
		if (key == null) return false;
		Vector2 size = button.Launcher != null ? button.Dimensions : new Vector2(button.Radius * 2f);
		if (button.Launcher != null) Draw(batch, button, color, selected: pressed, hideLabel: true);
		else if (!CustomControlTextures.Draw(batch, button.CustomTexture, button.Center, size, pressed ? Color.White : color)) {
			if (button.Appearance != null) DrawSurface(batch, button.Appearance, button.Center, button.Radius, color, pressed);
			else NativeControlTheme.Legacy(batch, "ItemButtonFrame", button.Center, button.Radius * 2f, pressed ? Color.White : color);
		}
		string label = string.IsNullOrWhiteSpace(button.Name) ? MobileModKeybinds.FunctionName(key) : button.Name.Trim();
		DrawFittedModLabel(batch, label, button.Center, size, pressed ? Color.White : color);
		return true;
	}

	private static void DrawFittedModLabel(SpriteBatch batch, string text, Vector2 center, Vector2 size, Color color)
	{
		if (string.IsNullOrEmpty(text)) return;
		var font = FontAssets.MouseText.Value;
		var key = new ModLabelKey(text, (int)MathF.Round(size.X), (int)MathF.Round(size.Y));
		if (!modLabelCache.TryGetValue(key, out FittedModLabel cached)) {
			// Keep even a two-line label inside the inscribed square of a round key.
			// Reserve a pixel on each side for the text outline.
			Vector2 area = Vector2.Max(Vector2.One, size * .70f - new Vector2(2f));
			float Fit(Vector2 measure) => Math.Min(area.X / Math.Max(1, measure.X), area.Y / Math.Max(1, measure.Y));
			Vector2 measure = font.MeasureString(text);
			float scale = Fit(measure);
			cached = new FittedModLabel(false, text, null, scale);
			if (text.Length > 3 && measure.X * scale > area.X * .99f) {
				// Split near the middle only if two lines are more legible in this icon.
				int mid = text.Length / 2;
				if (char.IsLowSurrogate(text[mid])) mid++;
				string first = text[..mid].TrimEnd();
				string second = text[mid..].TrimStart();
				var two = font.MeasureString(first + "\n" + second);
				float larger = Fit(two);
				if (larger > scale * 1.12f) {
					cached = new FittedModLabel(true, first, second, larger);
				}
			}
			if (modLabelCache.Count >= 256) modLabelCache.Clear();
			modLabelCache[key] = cached;
		}
		if (cached.TwoLines) {
			float offset = font.LineSpacing * cached.Scale * .5f;
			Utils.DrawBorderString(batch, cached.Line1, center - new Vector2(0, offset), color, cached.Scale, .5f, .5f);
			Utils.DrawBorderString(batch, cached.Line2, center + new Vector2(0, offset), color, cached.Scale, .5f, .5f);
			return;
		}
		Utils.DrawBorderString(batch, cached.Line1, center, color, cached.Scale, .5f, .5f);
	}

	internal static void Draw(SpriteBatch batch, MobileControlButton button, Color color, bool selected = false, bool hideLabel = false)
	{
		MobileLauncherControl data = button.Launcher;
		bool mouseBinding = data.Type == "button" && data.String("keycode") is "ACTION_MouseMiddle" or "ACTION_MouseLeftAndRight" or "MOUSE_MIDDLE";
		bool held = MobileJoystickInput.LauncherHeld(button.Id)
			|| mouseBinding && button.Action != MobileControlAction.LauncherControl && MobileJoystickInput.IsActionDown(button.Action);
		bool toggled = MobileJoystickInput.LauncherToggled(button.Id);
		var gesture = MobileJoystickInput.LauncherState(button.Id);
		Vector2 dimensions = button.Dimensions;
		if (selected) color = Color.White;
		Vector2 center = button.Center;
		float rotation = data.Number("rotation");
		bool showLockedTarget = data.Type == "button" && MobileJoystickInput.TargetLockEnabled
			&& (button.Action == MobileControlAction.TargetLockToggle || data.String("keycode") is "ACTION_TargetLockToggle" or "TRIGGER_LockOn");
		bool custom = !showLockedTarget && !data.Flag("paintOverTexture")
			&& CustomControlTextures.Draw(batch, button.CustomTexture, center, dimensions, held || toggled ? Color.White : color, rotation);
		if (!custom && data.Type != "joystick")
			Sprite(batch, SurfaceFor(data, dimensions, pressed: held || toggled).Texture, center, dimensions, rotation, color);
		if (showLockedTarget)
			MobileControlArtwork.DrawActionIcon(batch, MobileControlAction.TargetLockToggle, center, Math.Min(dimensions.X, dimensions.Y) * .675f, color);
		else if (!custom && mouseBinding) {
			var action = data.String("keycode") == "ACTION_MouseLeftAndRight" ? MobileControlAction.MouseLeftAndRight : MobileControlAction.MouseMiddle;
			MobileControlArtwork.DrawActionIcon(batch, action, center, Math.Min(dimensions.X, dimensions.Y) * .72f, color);
		}
		else if (!custom && data.String("nativeTexture") is { Length: > 0 } nativeTexture && data.Type != "joystick")
			NativeControlTheme.Legacy(batch, nativeTexture, center, Math.Min(dimensions.X, dimensions.Y), color);
		else if (!custom && data.Type == "radialmenu" && gesture == null && !selected)
			NativeControlTheme.Legacy(batch, "PhoneRadialGlyph", center, Math.Min(dimensions.X, dimensions.Y) * .7f, color);
		if (!custom && data.Type == "joystick") {
			float radius = Math.Min(dimensions.X, dimensions.Y) / 2;
			Vector2 displacement = gesture?.Offset ?? Vector2.Zero;
			if (displacement.LengthSquared() > .75f * .75f) displacement = Vector2.Normalize(displacement) * .75f;
			displacement = Vector2.Transform(displacement, Matrix.CreateRotationZ(MathHelper.ToRadians(rotation)));
			Color bg = ColorValue(data.Data, "bgColor", 0xFF2A2A2A), stroke = ColorValue(data.Data, "strokeColor", 0xFFAAAAAA);
			bool userStroke = stroke.A > 0;
			NativeControlTheme.RalJoystick(batch, center, radius, displacement, color, held, data.Number("stickKnobSize", .4f),
				bg, userStroke ? stroke : RalControlStyle.Dark(bg) ? Color.White : Color.Black,
				data.Number("opacity", .35f), userStroke ? data.Number("borderOpacity", .5f) : data.Number("opacity", .35f) * .3f,
				data.Number("stickOpacity", .7f), strokeWidth: userStroke ? data.Number("strokeWidth", 1.5f) : 1.5f);
		}
		if (data.Type == "radialmenu" && (gesture != null || selected)) {
			int count = (int)data.Number("sectorCount", 8);
			float progress = gesture == null || data.Number("expandDuration") <= 0 ? 1 : Math.Clamp((float)((System.Diagnostics.Stopwatch.GetTimestamp() / (double)System.Diagnostics.Stopwatch.Frequency - gesture.Started) * 1000 / data.Number("expandDuration")), 0, 1);
			progress = progress * progress * (3 - 2 * progress);
			Vector2 expanded = dimensions * MathHelper.Lerp(1, data.Number("expandedScale", 2.5f), progress);
			Vector2 fullDimensions = dimensions * data.Number("expandedScale", 2.5f);
			Sprite(batch, SurfaceFor(data, dimensions).Texture, center, expanded, rotation, color);
			if (gesture?.Sector is >= 0) {
				Surface highlight = SurfaceFor(data, fullDimensions, sector: gesture.Sector, count: count);
				Sprite(batch, highlight.Texture, center, expanded, rotation, ColorValue(data.Data, "selectedColor", 0x99FFFFFF));
			}
			var sectors = data.Data["sectors"] as JArray;
			for (int i = 0; i < count; i++) {
				Vector2 direction = Vector2.Transform(Direction(i, count), Matrix.CreateRotationZ(MathHelper.ToRadians(rotation)));
				Vector2 position = center + direction * Math.Min(expanded.X, expanded.Y) * .36f;
				if (sectors != null && i < sectors.Count) Label(batch, sectors[i].Value<string>("label") ?? (i + 1).ToString(), position, dimensions * .7f, color);
				if (data.Flag("showDividers", true)) {
					float angle = (i + .5f) * MathHelper.TwoPi / count + MathHelper.ToRadians(rotation) - MathHelper.PiOver2;
					batch.Draw(TextureAssets.MagicPixel.Value, center, null, ColorValue(data.Data, "dividerColor", 0x66FFFFFF), angle, Vector2.Zero,
						new Vector2(Math.Min(expanded.X, expanded.Y) / 2, 1), SpriteEffects.None, 0);
				}
			}
		}
		string text = data.Type == "button" && !mouseBinding && !showLockedTarget ? data.String("name") : "";
		if (!hideLabel && !custom && !string.IsNullOrWhiteSpace(text))
			Label(batch, text, center, dimensions * .8f, RalControlStyle.Paint(ColorValue(data.Data, "textColor", 0xFFFFFFFF), data.Number("textOpacity", .9f)) * (color.A / 255f));
	}
	internal static Vector2 Direction(int slot, int count) => new(MathF.Sin(slot * MathHelper.TwoPi / count), -MathF.Cos(slot * MathHelper.TwoPi / count));
	internal static void Label(SpriteBatch batch, string text, Vector2 center, Vector2 dimensions, Color color)
	{
		Vector2 measure = FontAssets.MouseText.Value.MeasureString(text);
		float scale = Math.Min(.8f, Math.Min(dimensions.X / Math.Max(1, measure.X), dimensions.Y / Math.Max(1, measure.Y)));
		Utils.DrawBorderString(batch, text, center, color, scale, .5f, .5f);
	}
}
