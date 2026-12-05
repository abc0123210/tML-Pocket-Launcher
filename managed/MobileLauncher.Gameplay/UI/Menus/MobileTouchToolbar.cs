using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;

namespace MobileJoystick;

public partial class MobileMenuSystem
{
    private const float MinToolbarScale = .65f, MaxToolbarScale = 1.5f;
    private float toolbarPixels;
    private bool toolbarPressed, toolbarMoving, toolbarOwnsPointer;
    private Vector2 toolbarGrab;

    private void LayoutTouchToolbar(int width, int height, bool editing, bool blocked)
    {
        var config = MobileJoystickConfig.Instance;
        float factor = Math.Clamp(config.EditorToolbarScale, MinToolbarScale, MaxToolbarScale);
        if (!float.IsFinite(factor)) factor = 1f;
        float baseScale = Math.Min(layout.Scale, Math.Min(width / (740f * MaxToolbarScale), height / (310f * MaxToolbarScale)));
        // On small screens use all available space at the top of the slider's range.
        toolbarPixels = editing ? Math.Max(.01f, baseScale * factor) : layout.Scale;
        float s = toolbarPixels;
        float x = (width - 536 * s) * .5f, y = 14 * s;
        if (editing) {
            if (config.EditorToolbarX is float nx && float.IsFinite(nx)) x = nx * width;
            if (config.EditorToolbarY is float ny && float.IsFinite(ny)) y = ny * height;
            x = Math.Clamp(x, 120 * s, Math.Max(120 * s, width - 616 * s));
            y = Math.Clamp(y, 0, Math.Max(0, height - 288 * s));
        }
        touchEditorPanel = new Rectangle((int)x, (int)y, (int)(536 * s), (int)((editing ? 176 : 200) * s));
        toolbarOwnsPointer = false;
        if (!editing || (blocked && !toolbarPressed)) { toolbarMoving = toolbarPressed = false; return; }
        var track = EditorScreenAt(164, 124, 350, 42);
        if (pressed && !editorDragging && !editorSizing) {
            Point start = pressPosition.ToPoint();
            toolbarPressed = touchEditorPanel.Contains(start) || EditorScreenAt(0, 184, 536, 60).Contains(start)
                || EditorScreenAt(-120, 10, 114, 44).Contains(start) || EditorScreenAt(-120, 60, 114, 44).Contains(start);
            toolbarGrab = pressPosition - new Vector2(x, y);
            toolbarMoving = false;
        }
        toolbarOwnsPointer = toolbarPressed;
        if (toolbarPressed && (down || released)) {
            float threshold = Math.Max(4f, 8f * s);
            toolbarMoving |= Vector2.DistanceSquared(pointer, pressPosition) >= threshold * threshold;
            if (toolbarMoving) {
                Vector2 target = pointer - toolbarGrab;
                config.EditorToolbarX = Math.Clamp(target.X, 120*s, Math.Max(120*s,width-616*s)) / width;
                config.EditorToolbarY = Math.Clamp(target.Y, 0, Math.Max(0,height-288*s)) / height;
                consumed = modDirty = true;
            } else if (released && track.Contains(pressPosition.ToPoint()) && track.Contains(pointer.ToPoint())) {
                config.EditorToolbarScale = MathHelper.Lerp(MinToolbarScale, MaxToolbarScale,
                    Math.Clamp((pointer.X - track.X) / Math.Max(1, track.Width), 0f, 1f));
                consumed = modDirty = true;
            }
        }
        if (!down || released) toolbarMoving = toolbarPressed = false;
    }

    private void DrawToolbarAdjustment(SpriteBatch batch)
    {
        Label(batch, T("EditorBarSize"), EditorAt(10,124,148,42), .68f, true);
        var rail = EditorAt(164,138,350,14);
        float amount = Math.Clamp((MobileJoystickConfig.Instance.EditorToolbarScale - MinToolbarScale) / (MaxToolbarScale - MinToolbarScale),0f,1f);
        MobileMenuFrame.Draw(batch, Texture("EditorSliderTrack"), rail, Color.White, toolbarPixels, 6);
        int w = Math.Max(2,(int)(25 * toolbarPixels)), h = Math.Max(2,(int)(32 * toolbarPixels));
        batch.Draw(Texture("PlayerSliderKnob"), new Rectangle(rail.X + (int)(amount * rail.Width) - w/2, rail.Center.Y - h/2, w, h), Color.White);
    }
}
