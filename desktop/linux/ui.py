# SPDX-License-Identifier: GPL-3.0-or-later
"""GTK presentation for TinyFlow. All callbacks and methods run on the GTK thread."""
import math
from pathlib import Path

import gi

gi.require_version('Gtk', '3.0')
try:
    gi.require_version('GtkLayerShell', '0.1')
    from gi.repository import GtkLayerShell
except (ValueError, ImportError) as exc:
    raise RuntimeError('TinyFlow requires GtkLayerShell 0.1') from exc
from gi.repository import Gdk, GdkPixbuf, GLib, Gtk, Pango

CSS = b'''
window { background: #101110; color: #f6f6f1; }
headerbar { background: #101110; color: #f6f6f1; border: none; box-shadow: none; }
window.bubble-window { background: transparent; }
.root { padding: 18px 24px 24px; background: #101110; }
.center-heading { padding: 24px 24px 0; background: #101110; border: none; box-shadow: none; }
.center-title { font-size: 24px; font-weight: 800; letter-spacing: -0.6px; }
.muted { color: #bcbeb6; font-size: 12px; }
.section { font-weight: 700; font-size: 14px; }
.card { background: #242522; border-radius: 16px; padding: 14px; }
.row { padding: 2px 0; }
button { background: #343630; color: #f6f6f1; border: 0; border-radius: 10px; box-shadow: none; text-shadow: none; padding: 7px 12px; font-weight: 700; }
button:hover { background: #45483e; }
button.accent { background: #dafa87; color: #1a1b19; }
button.accent:hover { background: #e5ffab; }
button.flat { background: transparent; color: #bcbeb6; }
button.flat:hover { background: #343630; color: #fff; }
button.exit { background: #c8323e; color: #fff; min-height: 30px; padding: 0 13px; border-radius: 15px; font-size: 13px; }
button.exit:hover { background: #da3945; }
button.exit:active { background: #a82430; }
button.exit.dismiss { min-width: 30px; padding: 0; font-size: 18px; }
button.language-row { background: transparent; padding: 5px 8px; font-weight: normal; }
button.language-row:hover { background: #343630; }
.active-badge { background: #39452b; color: #dafa87; border-radius: 12px; padding: 3px 10px; font-size: 12px; font-weight: 700; }
button.trash { padding: 6px 9px; }
button.trash:hover { color: #ffaaa2; }
button.timer { border-radius: 999px; padding: 5px 16px; }
popover.choices { background: #2c2e28; border: 1px solid #42443e; border-radius: 18px; padding: 5px; }
.choices list, .choices viewport { background: transparent; }
.choices row { color: #f6f6f1; border-radius: 16px; padding: 6px 12px; min-height: 20px; }
.choices row:hover, .choices row:focus { background: #45483e; }
.choices row:selected { background: #39452b; color: #dafa87; }
.shortcut { background: #343630; color: #f6f6f1; border-radius: 7px; padding: 5px 9px; font-weight: 700; }
switch { background: #42443e; border: 0; box-shadow: none; }
switch:checked { background: #dafa87; }
switch slider { background: #f6f6f1; border: 0; box-shadow: none; }
switch:checked slider { background: #1a1b19; }
progressbar trough { background: #42443e; border-radius: 5px; min-height: 4px; }
progressbar progress { background: #dafa87; border-radius: 5px; min-height: 4px; }
.pill { background: #1a1b19; border: 1px solid #42443e; border-radius: 32px; padding: 5px; }
.pill button { min-width: 38px; min-height: 38px; padding: 0; border-radius: 24px; font-size: 16px; }
.pill button.confirm { background: #dafa87; color: #1a1b19; }
.pill button.language { background: transparent; color: #f6f6f1; font-size: 13px; }
.pill button:disabled { opacity: .5; }
.pill.recovery button { padding: 0 12px; }
.pill.recovery button.confirm { padding: 0 24px; }
.caption { background: #1a1b19; border: 1px solid #42443e; border-radius: 14px; padding: 8px 12px; }
'''


def _label(text, style=None):
    widget = Gtk.Label(label=text, xalign=0)
    if style:
        widget.get_style_context().add_class(style)
    return widget


def _button(text, callback, style=None):
    button = Gtk.Button(label=text)
    if style:
        button.get_style_context().add_class(style)
    button.connect('clicked', lambda *_: callback())
    return button


class _Picker(Gtk.MenuButton):
    """Keep the menu short even when the language catalog grows."""
    def __init__(self, changed=None):
        super().__init__()
        self.changed = changed
        self.value = None
        self.label = _label('')
        self.label.set_ellipsize(Pango.EllipsizeMode.END)
        box = Gtk.Box(spacing=10)
        box.pack_start(self.label, True, True, 0)
        box.pack_end(Gtk.Image.new_from_icon_name('pan-down-symbolic', Gtk.IconSize.MENU), False, False, 0)
        self.add(box)
        self.menu = Gtk.Popover.new(self)
        self.menu.get_style_context().add_class('choices')
        self.set_popover(self.menu)
        self.options = Gtk.ListBox()
        self.options.connect('row-activated', self._choose)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.set_max_content_height(160)
        scroll.set_propagate_natural_height(True)
        scroll.add(self.options)
        self.menu.add(scroll)
        scroll.show_all()
        self.menu.connect('map', lambda *_: GLib.idle_add(self._focus_selected))

    def _focus_selected(self):
        if self.menu.get_mapped() and self.value is not None:
            # Arrow navigation followed by Escape must not commit a new choice.
            row = self.options.get_row_at_index(self.keys.index(self.value))
            self.options.select_row(row)
            row.grab_focus()
            bounds = row.get_allocation()
            self.options.get_adjustment().clamp_page(bounds.y, bounds.y + bounds.height)
        return False

    def set_choices(self, choices, preferred):
        for row in self.options.get_children():
            row.destroy()
        self.choices = choices
        self.keys = list(choices)
        for name in choices.values():
            self.options.add(_label(name))
        self.options.show_all()
        self.set_sensitive(bool(choices))
        self.select(preferred if preferred in choices else next(iter(choices), None))

    def select(self, key):
        self.value = key
        name = self.choices.get(key, 'No languages available')
        self.label.set_text(name)
        self.get_accessible().set_name(name)

    def _choose(self, _, row):
        self.select(self.keys[row.get_index()])
        self.menu.popdown()
        if self.changed:
            self.changed(self.value)


class UI:
    def __init__(self, on_toggle, on_cancel, on_switch, on_download, on_select,
                 on_autostart, on_quit, on_remove, on_visibility_change,
                 on_captions, on_limit, on_keep, limits):
        self.on_download, self.on_select = on_download, on_select
        self.on_remove = on_remove
        self.on_autostart = on_autostart
        self.on_toggle, self.on_cancel, self.on_switch = on_toggle, on_cancel, on_switch
        self.on_quit = on_quit
        self.on_visibility_change = on_visibility_change
        self.on_captions, self.on_limit, self.on_keep = on_captions, on_limit, on_keep
        self.limits = limits
        self.languages, self.selected, self.current = {}, [], ''
        self._autostart = False
        self._captions, self._limit = False, 5
        self._message = ''
        self._shortcut = 'Alt + Space'
        self.window = self.bubble = None
        self._dialogs = set()
        self._rows_dirty = True
        self._progress_bars = {}
        self.downloads = {}
        self._syncing = False
        self._level = 0.0
        self._phase = 0.0
        self._processing = False
        self._timer = None
        self._can_switch = False

    def _ensure_style(self):
        if getattr(self, '_styled', False):
            return
        provider = Gtk.CssProvider()
        provider.load_from_data(CSS)
        Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        self._styled = True

    def _build_window(self):
        if self.window is not None:
            return
        self._ensure_style()
        self.window = Gtk.Window(title='TinyFlow')
        self.window.set_icon_from_file(str(Path(__file__).with_name('tinyflow.svg')))
        self.window.set_default_size(390, -1)
        self.window.set_resizable(False)
        self.window.connect('delete-event', self._close)
        self.window.connect('hide', self._hidden)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=18)
        root.get_style_context().add_class('root')
        self.window.add(root)
        heading = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        logo = Gtk.Image.new_from_pixbuf(GdkPixbuf.Pixbuf.new_from_file_at_scale(
            str(Path(__file__).with_name('tinyflow.svg')), 40, 40, True))
        heading.pack_start(logo, False, False, 0)
        names = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        names.pack_start(_label('TinyFlow', 'center-title'), False, False, 0)
        names.pack_start(_label('Offline dictation', 'muted'), False, False, 0)
        heading.pack_start(names, True, True, 0)
        close = _button('×', self.window.hide, 'exit')
        close.get_style_context().add_class('dismiss')
        close.set_valign(Gtk.Align.CENTER)
        close.get_accessible().set_name('Close')
        heading.pack_end(close, False, False, 0)
        # Use the branded header instead of a second compositor/GTK title bar.
        heading.get_style_context().add_class('center-heading')
        self.window.set_titlebar(heading)

        root.pack_start(_label('Language models', 'section'), False, False, 0)
        self.model_card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        self.model_card.get_style_context().add_class('card')
        root.pack_start(self.model_card, True, True, 0)
        self.model_card.pack_start(_label('Selected languages', 'muted'), False, False, 0)
        scroller = Gtk.ScrolledWindow()
        scroller.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroller.set_min_content_height(36)
        scroller.set_max_content_height(128)
        scroller.set_propagate_natural_height(True)
        self.rows = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        scroller.add(self.rows)
        self.model_card.pack_start(scroller, True, True, 0)
        picker_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        self.picker = _Picker()
        self.picker.set_size_request(186, -1)
        self.picker.set_has_tooltip(True)
        self.picker.connect('query-tooltip', self._language_tooltip)
        picker_row.pack_start(self.picker, True, True, 0)
        self.add_button = _button('Add / download', self._download, 'accent')
        picker_row.pack_start(self.add_button, False, False, 0)
        self.model_card.pack_start(picker_row, False, False, 0)

        settings = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        settings.get_style_context().add_class('card')

        def add_setting(name, control):
            row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
            row.pack_start(_label(name, 'section'), True, True, 0)
            row.pack_end(control, False, False, 0)
            settings.pack_start(row, False, False, 0)

        self.autostart = Gtk.Switch()
        self.autostart.connect('notify::active', self._autostart_changed)
        add_setting('Start automatically', self.autostart)
        self.caption_switch = Gtk.Switch()
        self.caption_switch.set_tooltip_text('Show an on-device preview during your next dictation')
        self.caption_switch.connect('notify::active', self._captions_changed)
        add_setting('Live captions', self.caption_switch)
        self.limit_picker = _Picker(self.on_limit)
        self.limit_picker.get_style_context().add_class('timer')
        self.limit_picker.label.set_ellipsize(Pango.EllipsizeMode.NONE)
        self.limit_picker.set_choices(self.limits, self._limit)
        self.limit_picker.set_tooltip_text('Applies to your next dictation')
        add_setting('Recording limit', self.limit_picker)
        self.shortcut = _label(self._shortcut, 'shortcut')
        add_setting('Start or finish dictation', self.shortcut)
        root.pack_start(settings, False, False, 0)
        footer = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        self.status = _label('', 'muted')
        self.status.set_line_wrap(True)
        self.status.set_max_width_chars(32)
        self.status.set_width_chars(1)
        footer.pack_start(self.status, True, True, 0)
        quit_button = _button('Quit TinyFlow', self.on_quit, 'exit')
        quit_button.set_valign(Gtk.Align.CENTER)
        footer.pack_end(quit_button, False, False, 0)
        root.pack_end(footer, False, False, 0)

    def _build_bubble(self):
        if self.bubble is not None:
            return
        self._ensure_style()
        self.bubble = Gtk.Window(type=Gtk.WindowType.TOPLEVEL)
        self.bubble.connect('hide', self._bubble_hidden)
        self.bubble.set_title('TinyFlow recording')
        self.bubble.set_decorated(False)
        self.bubble.set_app_paintable(True)
        self.bubble.get_style_context().add_class('bubble-window')
        screen = self.bubble.get_screen()
        visual = screen.get_rgba_visual()
        if visual:
            self.bubble.set_visual(visual)
        self.bubble.connect('draw', self._clear_background)
        GtkLayerShell.init_for_window(self.bubble)
        GtkLayerShell.set_layer(self.bubble, GtkLayerShell.Layer.OVERLAY)
        GtkLayerShell.set_keyboard_mode(self.bubble, GtkLayerShell.KeyboardMode.NONE)
        GtkLayerShell.set_anchor(self.bubble, GtkLayerShell.Edge.BOTTOM, True)
        GtkLayerShell.set_margin(self.bubble, GtkLayerShell.Edge.BOTTOM, 28)
        GtkLayerShell.set_exclusive_zone(self.bubble, 0)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        self.bubble.add(root)
        self.caption_label = _label('', 'caption')
        self.caption_label.set_single_line_mode(True)
        self.caption_label.set_ellipsize(Pango.EllipsizeMode.START)
        self.caption_label.set_width_chars(36)
        self.caption_label.set_max_width_chars(36)
        self.caption_label.set_no_show_all(True)
        root.pack_start(self.caption_label, False, False, 0)
        pill = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=5)
        self.pill = pill
        pill.set_halign(Gtk.Align.CENTER)
        pill.get_style_context().add_class('pill')
        root.pack_start(pill, False, False, 0)
        self.cancel = _button('×', self.on_cancel, 'flat')
        self.cancel.set_tooltip_text('Cancel dictation')
        pill.pack_start(self.cancel, False, False, 0)
        self.wave = Gtk.DrawingArea()
        self.wave.set_size_request(98, 38)
        self.wave.connect('draw', self._draw_wave)
        pill.pack_start(self.wave, False, False, 0)
        self.switch = _button('', self.on_switch, 'language')
        self.switch.set_tooltip_text('Switch language')
        pill.pack_start(self.switch, False, False, 0)
        self.confirm = _button('✓', self.on_toggle, 'confirm')
        self.confirm.set_tooltip_text('Finish dictation')
        pill.pack_start(self.confirm, False, False, 0)
        self.recovery = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=5)
        self.recovery.get_style_context().add_class('pill')
        self.recovery.get_style_context().add_class('recovery')
        self.recovery_label = _label('')
        self.recovery.pack_start(self.recovery_label, True, True, 10)
        self.recovery.pack_start(_button('Discard', self.on_cancel, 'flat'), False, False, 0)
        self.recovery.pack_start(_button('Keep', self.on_keep, 'confirm'), False, False, 0)
        self.recovery.set_no_show_all(True)
        root.pack_start(self.recovery, False, False, 0)

    @staticmethod
    def _clear_background(_widget, cr):
        import cairo
        cr.set_operator(cairo.OPERATOR_SOURCE)
        cr.set_source_rgba(0, 0, 0, 0)
        cr.paint()
        cr.set_operator(cairo.OPERATOR_OVER)
        return False

    def _close(self, window, _event):
        window.hide()
        return True

    def present(self):
        self._build_window()
        self._sync_window()
        self.window.show_all()
        self.window.present()

    def update(self, languages, selected, current, autostart, captions, limit):
        changed = (self.languages, self.selected, self.current) != (languages, selected, current)
        self.languages, self.selected, self.current = dict(languages), list(selected), current
        self._autostart = autostart
        self._captions, self._limit = captions, limit
        self._rows_dirty |= changed
        if self.window is not None and self.window.get_visible():
            self._sync_window()

    def _sync_window(self):
        self._syncing = True
        self.autostart.set_active(self._autostart)
        self.caption_switch.set_active(self._captions)
        self.limit_picker.select(self._limit)
        self._syncing = False
        self.status.set_text(self._message)
        self.shortcut.set_text(self._shortcut)
        if not self._rows_dirty:
            self._update_add_button()
            for code, bar in self._progress_bars.items():
                percent = self.downloads[code]
                bar.set_fraction(max(0.0, min(100.0, percent)) / 100.0)
                bar.set_text(f'Downloading… {percent:.0f}%')
            return
        available = {c: name for c, name in self.languages.items() if c not in self.selected}
        preferred = self.picker.value
        if preferred not in available and not self.selected:
            preferred = 'en'
        self.picker.set_choices(available, preferred)
        self._update_add_button()
        self._render_rows()
        self._rows_dirty = False

    def _update_add_button(self):
        self.add_button.set_sensitive(self.picker.value is not None and not self.downloads)

    def _language_tooltip(self, picker, x, y, keyboard, tooltip):
        if not picker.label.get_layout().is_ellipsized():
            return False
        tooltip.set_text(picker.label.get_text())
        return True

    def _render_rows(self):
        self._progress_bars = {}
        for child in self.rows.get_children():
            self.rows.remove(child)
        if not self.selected:
            self.rows.pack_start(_label('Add a language to get started.', 'muted'), False, False, 8)
        for code in self.selected:
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=5)
            box.get_style_context().add_class('row')
            line = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
            name = self.languages.get(code, code)
            choose = Gtk.Button()
            choose.get_style_context().add_class('language-row')
            choose.connect('clicked', lambda _, c=code: self.on_select(c))
            choose.get_accessible().set_name(name + (' (active)' if code == self.current else ''))
            content = Gtk.Box(spacing=8)
            content.pack_start(_label(name), True, True, 0)
            if code == self.current:
                content.pack_end(_label('Active', 'active-badge'), False, False, 0)
            choose.add(content)
            line.pack_start(choose, True, True, 0)
            remove = Gtk.Button.new_from_icon_name('user-trash-symbolic', Gtk.IconSize.BUTTON)
            remove.get_style_context().add_class('flat')
            remove.get_style_context().add_class('trash')
            remove.connect('clicked', lambda _, c=code: self.on_remove(c))
            remove.set_tooltip_text('Remove ' + name)
            remove.get_accessible().set_name('Remove ' + name)
            line.pack_end(remove, False, False, 0)
            box.pack_start(line, False, False, 0)
            self._add_progress(box, code)
            self.rows.pack_start(box, False, False, 0)
        # Downloads can precede selection; keep their progress visible too.
        for code in self.downloads:
            if code not in self.selected:
                box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=5)
                box.pack_start(_label(self.languages.get(code, code), 'muted'), False, False, 0)
                self._add_progress(box, code)
                self.rows.pack_start(box, False, False, 0)
        self.rows.show_all()

    def _add_progress(self, box, code):
        if code in self.downloads:
            bar = Gtk.ProgressBar()
            self._progress_bars[code] = bar
            bar.set_fraction(max(0.0, min(100.0, self.downloads[code])) / 100.0)
            bar.set_show_text(True)
            bar.set_text(f'Downloading… {self.downloads[code]:.0f}%')
            box.pack_start(bar, False, False, 0)

    def _download(self):
        code = self.picker.value
        if code and not self.downloads:
            self.on_download(code)

    def _autostart_changed(self, switch, _property):
        if not self._syncing:
            self.on_autostart(switch.get_active())

    def _captions_changed(self, switch, _property):
        if not self._syncing:
            self.on_captions(switch.get_active())

    def progress(self, code, percent):
        existed = code in self.downloads
        if percent is None:
            self.downloads.pop(code, None)
        else:
            self.downloads[code] = float(percent)
        if existed != (code in self.downloads):
            self._rows_dirty = True
        if self.window is None or not self.window.get_visible():
            return
        if self._rows_dirty:
            self._sync_window()
        elif code in self._progress_bars:
            bar = self._progress_bars[code]
            bar.set_fraction(max(0.0, min(100.0, self.downloads[code])) / 100.0)
            bar.set_text(f'Downloading… {self.downloads[code]:.0f}%')

    def message(self, text):
        self._message = text or ''
        if self.window is not None and self.window.get_visible():
            self.status.set_text(self._message)

    def set_shortcut(self, text):
        self._shortcut = text
        if self.window is not None and self.window.get_visible():
            self.shortcut.set_text(text)

    def visible(self):
        return bool((self.window is not None and self.window.get_visible()) or
                    (self.bubble is not None and self.bubble.get_visible()) or
                    any(dialog.get_visible() for dialog in self._dialogs))

    def _hidden(self, _widget):
        self.on_visibility_change()

    def _bubble_hidden(self, widget):
        if self._timer is not None:
            GLib.source_remove(self._timer)
            self._timer = None
        self._hidden(widget)

    def recover(self, text):
        self._build_window()
        dialog = Gtk.Dialog(title='Dictation not inserted', transient_for=self.window, modal=True)
        self._dialogs.add(dialog)
        dialog.connect('hide', self._hidden)
        dialog.connect('destroy', lambda widget: self._dialogs.discard(widget))
        dialog.add_button('Close', Gtk.ResponseType.CLOSE)
        dialog.add_button('Copy', Gtk.ResponseType.ACCEPT)
        dialog.set_default_size(420, 240)
        content = dialog.get_content_area()
        content.set_spacing(10)
        content.set_border_width(16)
        content.pack_start(_label('Your dictation could not be inserted. You can copy it below.'), False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.AUTOMATIC, Gtk.PolicyType.AUTOMATIC)
        view = Gtk.TextView()
        view.set_editable(False)
        view.set_cursor_visible(True)
        view.set_wrap_mode(Gtk.WrapMode.WORD_CHAR)
        view.get_buffer().set_text(text)
        scroll.add(view)
        content.pack_start(scroll, True, True, 0)

        def response(widget, response_id):
            if response_id == Gtk.ResponseType.ACCEPT:
                buffer = view.get_buffer()
                start, end = buffer.get_bounds()
                Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_text(buffer.get_text(start, end, False), -1)
            view.get_buffer().set_text('')
            widget.destroy()

        dialog.connect('response', response)
        dialog.show_all()

    def record(self, short_code: str, can_switch: bool):
        self._build_bubble()
        self._processing = False
        self.recovery.hide()
        self.wave.set_tooltip_text(None)
        self._can_switch = can_switch
        self.switch.set_label(short_code.upper())
        self.switch.set_sensitive(can_switch)
        self.cancel.set_sensitive(True)
        self.confirm.set_sensitive(True)
        self.bubble.show_all()
        if self._timer is None:
            self._timer = GLib.timeout_add(50, self._animate)

    def level(self, value: float):
        self._level = max(0.0, min(1.0, float(value)))

    def caption(self, text):
        if self.bubble is None:
            return
        label = self.caption_label
        text = " ".join(text.split())
        if label.get_text() != text:
            label.set_text(text)
        label.set_visible(bool(text))

    def processing(self):
        self._processing = True
        self.caption('')
        if self.bubble is None or not self.bubble.get_visible():
            return
        self.cancel.set_sensitive(True)
        self.confirm.set_sensitive(False)
        self.switch.set_sensitive(False)
        self.wave.set_tooltip_text('Processing…')
        self.wave.queue_draw()

    def offer_keep(self, reason):
        self.caption('')
        self.pill.hide()
        self.recovery_label.set_text(
            'Recognition fell behind. Keep partial text?' if reason == 'overload'
            else 'Recording limit reached')
        for child in self.recovery.get_children():
            child.show()
        self.recovery.show()
        if self._timer is not None:
            GLib.source_remove(self._timer)
            self._timer = None

    def hide_bubble(self):
        if self.bubble is not None:
            self.caption('')
            self.recovery.hide()
            self.bubble.hide()
            self.wave.set_tooltip_text(None)
        if self._timer is not None:
            GLib.source_remove(self._timer)
            self._timer = None
        self._level = 0.0

    def _animate(self):
        if self.bubble is None or not self.bubble.get_visible():
            self._timer = None
            return False
        self._phase += .22
        self.wave.queue_draw()
        return True

    def _draw_wave(self, widget, cr):
        width, height = widget.get_allocated_width(), widget.get_allocated_height()
        cr.set_source_rgb(.85, .98, .53) if self._processing else cr.set_source_rgb(.96, .96, .94)
        cr.set_line_width(3)
        cr.set_line_cap(1)
        for i in range(10):
            movement = abs(math.sin(self._phase + i * .75))
            amount = (.18 + .32 * movement) if self._processing else (.08 + self._level * (.25 + .75 * movement))
            half = 2 + min(1, amount) * 13
            x = 10 + i * (width - 20) / 9
            cr.move_to(x, height / 2 - half)
            cr.line_to(x, height / 2 + half)
            cr.stroke()
        return False
