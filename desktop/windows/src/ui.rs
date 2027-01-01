// SPDX-License-Identifier: GPL-3.0-or-later
//! TinyFlow's UI lives on the owner's Win32 message thread.
use crate::session::RecordingLimit;
use std::{
    cell::{Cell, RefCell},
    ffi::c_void,
    mem::{size_of, zeroed},
    ptr::{null, null_mut},
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*,
        Graphics::Gdi::*,
        System::LibraryLoader::GetModuleHandleW,
        UI::{
            Controls::{DRAWITEMSTRUCT, MEASUREITEMSTRUCT, ODS_FOCUS, ODS_SELECTED, WM_MOUSELEAVE},
            Input::KeyboardAndMouse::*,
            Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass},
            WindowsAndMessaging::*,
        },
    },
};

#[link(name = "user32")]
unsafe extern "system" {
    fn SetThreadDpiAwarenessContext(context: isize) -> isize;
    fn GetDpiForWindow(hwnd: HWND) -> u32;
    fn AdjustWindowRectExForDpi(rect: *mut RECT, style: u32, menu: BOOL, ex: u32, dpi: u32)
        -> BOOL;
}

#[link(name = "dwmapi")]
unsafe extern "system" {
    fn DwmSetWindowAttribute(hwnd: HWND, attribute: u32, value: *const c_void, size: u32) -> i32;
}

const ACTION: u32 = WM_APP + 10;
// The branded header owns the only close button, including under DWM.
const CENTER_STYLE: u32 = WS_POPUP | WS_CLIPCHILDREN;
const CENTER_EX: u32 = WS_EX_APPWINDOW | WS_EX_CONTROLPARENT;
const OVERLAY_EX: u32 = WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE;
const WIDTH: i32 = 457;
const HEIGHT: i32 = 580;
const ROW_SAVING: i32 = 46;
const PILL_W: i32 = 238;
const PILL_H: i32 = 52;
const PANEL_W: i32 = 392;
const CAPTION_H: i32 = 74;
const RECOVERY_H: i32 = 96;
const RECOVERY_KEEP: &str = "Keep transcript";
const RECOVERY_DISCARD: &str = "Discard";

const BG: u32 = rgb(16, 17, 16);
const CARD: u32 = rgb(36, 37, 34);
const BUTTON: u32 = rgb(52, 54, 48);
const BORDER: u32 = rgb(66, 68, 62);
const WHITE: u32 = rgb(246, 246, 241);
const MUTED: u32 = rgb(188, 190, 182);
const DIM: u32 = rgb(127, 130, 119);
const LIME: u32 = rgb(218, 250, 135);
const PILL: u32 = rgb(26, 27, 25);
const HOVER: u32 = rgb(69, 72, 62);
const FLYOUT: u32 = rgb(44, 46, 40);

const BACK: usize = 0;
const NEXT: usize = 1;
const SELECT: usize = 2;
const REMOVE: usize = 3;
const PICKER: usize = 6;
const ADD: usize = 7;
const AUTO: usize = 8;
const CAPTIONS: usize = 9;
const LIMIT: usize = 10;
const QUIT: usize = 11;
const CLOSE: usize = 12;
const OPTIONS: usize = 13;
const CONTROL_COUNT: usize = OPTIONS + 1;
const VISIBLE_ROWS: usize = 2;
const OPTION_HEIGHT: i32 = 32;

#[derive(Clone, Default)]
struct Model {
    languages: Vec<(String, String)>,
    selected: Vec<String>,
    current: String,
    auto: bool,
    shortcut: String,
    status: String,
    busy: bool,
    live_captions: bool,
    limit: RecordingLimit,
}

struct Center {
    owner: HWND,
    dpi: Cell<u32>,
    children: Cell<[HWND; CONTROL_COUNT]>,
    fonts: Cell<[HFONT; 4]>,
    flyout_brush: HBRUSH,
    model: RefCell<Model>,
    rows: RefCell<Vec<usize>>,
    choices: RefCell<Vec<usize>>,
    first_row: Cell<usize>,
    picker_row: Cell<usize>,
    hover: Cell<Option<usize>>,
    popup: Cell<Option<usize>>,
    popup_hover: Cell<Option<usize>>,
}

struct Overlay {
    owner: HWND,
    dpi: Cell<u32>,
    code: RefCell<String>,
    processing: Cell<bool>,
    can_switch: Cell<bool>,
    level: Cell<f32>,
    phase: Cell<f32>,
    hover: Cell<usize>,
    pressed: Cell<usize>,
    caption: RefCell<String>,
    recovery: Cell<Option<&'static str>>,
    recovery_widths: Cell<(i32, i32)>,
}

pub struct Ui {
    center: Box<Center>,
    overlay: Box<Overlay>,
    window: HWND,
    pill: HWND,
}

impl Ui {
    pub fn new(owner: HWND) -> Self {
        unsafe {
            let instance = GetModuleHandleW(null());
            register(
                w!("TinyFlowControlCenter"),
                Some(center_proc),
                instance,
                icon(instance),
            );
            register(
                w!("TinyFlowRecording"),
                Some(overlay_proc),
                instance,
                null_mut(),
            );
            Self {
                center: Box::new(Center {
                    owner,
                    dpi: Cell::new(96),
                    children: Cell::new([null_mut(); CONTROL_COUNT]),
                    fonts: Cell::new([null_mut(); 4]),
                    flyout_brush: CreateSolidBrush(FLYOUT),
                    model: RefCell::new(Model::default()),
                    rows: RefCell::new(Vec::new()),
                    choices: RefCell::new(Vec::new()),
                    first_row: Cell::new(0),
                    picker_row: Cell::new(0),
                    hover: Cell::new(None),
                    popup: Cell::new(None),
                    popup_hover: Cell::new(None),
                }),
                overlay: Box::new(Overlay {
                    owner,
                    dpi: Cell::new(96),
                    code: RefCell::new(String::new()),
                    processing: Cell::new(false),
                    can_switch: Cell::new(false),
                    level: Cell::new(0.0),
                    phase: Cell::new(0.0),
                    hover: Cell::new(0),
                    pressed: Cell::new(0),
                    caption: RefCell::new(String::new()),
                    recovery: Cell::new(None),
                    recovery_widths: Cell::new((164, 196)),
                }),
                window: null_mut(),
                pill: null_mut(),
            }
        }
    }

    pub fn show(&mut self) {
        unsafe {
            let _dpi_scope = DpiScope::enter();
            if self.window.is_null() {
                let work = active_work_area();
                self.window = create(
                    w!("TinyFlowControlCenter"),
                    w!("TinyFlow"),
                    CENTER_STYLE,
                    CENTER_EX,
                    &work,
                    WIDTH,
                    HEIGHT,
                    (&*self.center as *const Center).cast(),
                );
                if self.window.is_null() {
                    return;
                }
                let dark = 1i32;
                let value = (&dark as *const i32).cast();
                if DwmSetWindowAttribute(self.window, 20, value, 4) < 0 {
                    DwmSetWindowAttribute(self.window, 19, value, 4);
                }
                let dpi = dpi(self.window);
                let mut bounds = rect(0, 0, px(WIDTH, dpi), px(HEIGHT, dpi));
                AdjustWindowRectExForDpi(&mut bounds, CENTER_STYLE, 0, CENTER_EX, dpi);
                position(
                    self.window,
                    bounds.right - bounds.left,
                    bounds.bottom - bounds.top,
                    &work,
                    None,
                );
                self.center.build(self.window);
                self.center.sync(self.window, true, None);
            }
            if IsIconic(self.window) != 0 {
                ShowWindow(self.window, SW_RESTORE);
            } else {
                ShowWindow(self.window, SW_SHOW);
            }
            SetForegroundWindow(self.window);
        }
    }

    pub fn update(
        &mut self,
        languages: &[(String, String)],
        selected: &[String],
        current: &str,
        autostart: bool,
        shortcut: &str,
        status: &str,
        downloading: bool,
        live_captions: bool,
        limit: RecordingLimit,
    ) {
        let (rebuild, previous_picker) = {
            let old = self.center.model.borrow();
            (
                old.languages != languages || old.selected != selected || old.current != current,
                !self.window.is_null(),
            )
        };
        let picker = if rebuild && previous_picker {
            self.center.picker_code()
        } else {
            None
        };
        {
            let mut model = self.center.model.borrow_mut();
            if rebuild {
                model.languages = languages.to_vec();
                model.selected = selected.to_vec();
                current.clone_into(&mut model.current);
            }
            model.auto = autostart;
            shortcut.clone_into(&mut model.shortcut);
            status.clone_into(&mut model.status);
            model.busy = downloading;
            model.live_captions = live_captions;
            model.limit = limit;
        }
        if !self.window.is_null() {
            unsafe { self.center.sync(self.window, rebuild, picker.as_deref()) };
        }
    }

    pub fn record(&mut self, code: &str, can_switch: bool, processing: bool) {
        *self.overlay.code.borrow_mut() = code
            .chars()
            .take(2)
            .flat_map(char::to_uppercase)
            .take(2)
            .collect();
        self.overlay.processing.set(processing);
        self.overlay.can_switch.set(can_switch);
        unsafe {
            let _dpi_scope = DpiScope::enter();
            if self.pill.is_null() || IsWindowVisible(self.pill) == 0 {
                let work = active_work_area();
                if self.pill.is_null() {
                    self.pill = create(
                        w!("TinyFlowRecording"),
                        w!("TinyFlow recording"),
                        WS_POPUP,
                        OVERLAY_EX,
                        &work,
                        PILL_W,
                        PILL_H,
                        (&*self.overlay as *const Overlay).cast(),
                    );
                    if self.pill.is_null() {
                        return;
                    }
                }
                // Move onto the target monitor first; PMv2 can update the window DPI here.
                SetWindowPos(
                    self.pill,
                    HWND_TOPMOST,
                    work.left + (work.right - work.left) / 2,
                    work.bottom - (work.bottom - work.top) / 2,
                    0,
                    0,
                    SWP_NOSIZE | SWP_NOACTIVATE,
                );
                self.overlay.place(self.pill, &work);
                ShowWindow(self.pill, SW_SHOWNOACTIVATE);
                SetTimer(self.pill, 1, 50, None);
            }
            InvalidateRect(self.pill, null(), 0);
        }
    }

    /// Microphone level in percent (0–100).
    pub fn level(&mut self, level: u32) {
        self.overlay.level.set(level.min(100) as f32 / 100.0);
    }

    pub fn caption(&mut self, caption: String) {
        if self.pill.is_null() || self.overlay.recovery.get().is_some() {
            return;
        }
        let height_changed = self.overlay.caption.borrow().is_empty() != caption.is_empty();
        *self.overlay.caption.borrow_mut() = caption;
        unsafe {
            if height_changed {
                self.overlay.place(
                    self.pill,
                    &work_area(MonitorFromWindow(self.pill, MONITOR_DEFAULTTONEAREST)),
                );
            }
            InvalidateRect(self.pill, null(), 0);
        }
    }

    pub fn offer_recovery(&mut self, message: &'static str) {
        self.overlay.caption.borrow_mut().clear();
        self.overlay.recovery.set(Some(message));
        self.overlay.hover.set(0);
        self.overlay.pressed.set(0);
        if !self.pill.is_null() {
            unsafe {
                KillTimer(self.pill, 1);
                self.overlay.place(
                    self.pill,
                    &work_area(MonitorFromWindow(self.pill, MONITOR_DEFAULTTONEAREST)),
                );
                InvalidateRect(self.pill, null(), 0);
            }
        }
    }

    pub fn hide_recording(&mut self) {
        self.overlay.caption.borrow_mut().clear();
        self.overlay.recovery.set(None);
        self.overlay.level.set(0.0);
        self.overlay.phase.set(0.0);
        self.overlay.hover.set(0);
        self.overlay.pressed.set(0);
        if !self.pill.is_null() {
            unsafe {
                KillTimer(self.pill, 1);
                ShowWindow(self.pill, SW_HIDE);
            }
        }
    }
}

impl Drop for Ui {
    fn drop(&mut self) {
        unsafe {
            // Clear userdata before destroying; neither window may outlive its boxed state.
            for window in [self.pill, self.window] {
                if !window.is_null() && IsWindow(window) != 0 {
                    SetWindowLongPtrW(window, GWLP_USERDATA, 0);
                    DestroyWindow(window);
                }
            }
            for font in self.center.fonts.get() {
                DeleteObject(font);
            }
            DeleteObject(self.center.flyout_brush);
        }
    }
}

fn control_rect(id: usize, compact: bool) -> RECT {
    let shift = if compact { ROW_SAVING } else { 0 };
    match id {
        BACK => rect(345, 133, 30, 26),
        NEXT => rect(389, 133, 30, 26),
        SELECT | 4 => rect(38, 164 + 46 * ((id - SELECT) / 2) as i32, 339, 39),
        REMOVE | 5 => rect(381, 164 + 46 * ((id - REMOVE) / 2) as i32, 38, 39),
        PICKER => rect(38, 257 - shift, 190, 38),
        ADD => rect(236, 257 - shift, 183, 38),
        AUTO => rect(38, 337 - shift, 381, 30),
        CAPTIONS => rect(38, 371 - shift, 381, 30),
        LIMIT => rect(286, 409 - shift, 133, 38),
        QUIT => rect(317, 524 - shift, 116, 30),
        CLOSE => rect(403, 31, 30, 30),
        _ => rect(0, 0, 0, 0),
    }
}

impl Center {
    fn child(&self, id: usize) -> HWND {
        self.children.get()[id]
    }

    unsafe fn build(&self, hwnd: HWND) {
        let labels = [
            w!("Previous languages"),
            w!("More languages"),
            w!("Select"),
            w!("Remove"),
            w!("Select"),
            w!("Remove"),
            w!("Available languages"),
            w!("Add / download"),
            w!("Start automatically"),
            w!("Live captions"),
            w!("Recording limit"),
            w!("Quit TinyFlow"),
            w!("Close"),
            w!("Options"),
        ];
        self.children.set(std::array::from_fn(|id| {
            let (class, style) = if id == OPTIONS {
                (
                    w!("LISTBOX"),
                    WS_CHILD
                        | WS_CLIPSIBLINGS
                        | (LBS_NOTIFY | LBS_OWNERDRAWFIXED | LBS_HASSTRINGS | LBS_NOINTEGRALHEIGHT)
                            as u32,
                )
            } else {
                (
                    w!("BUTTON"),
                    WS_CHILD | WS_CLIPSIBLINGS | WS_TABSTOP | BS_OWNERDRAW as u32,
                )
            };
            let child = CreateWindowExW(
                0,
                class,
                labels[id],
                style,
                0,
                0,
                0,
                0,
                hwnd,
                (100 + id) as HMENU,
                GetModuleHandleW(null()),
                null(),
            );
            if !child.is_null() {
                SetWindowSubclass(
                    child,
                    Some(center_control_proc),
                    id,
                    self as *const Self as usize,
                );
            }
            child
        }));
        self.layout(hwnd, dpi(hwnd));
    }

    unsafe fn layout(&self, hwnd: HWND, dpi: u32) {
        self.close_popup(true);
        self.dpi.set(dpi);
        let old = self.fonts.replace([
            font(dpi, 12, 400),
            font(dpi, 15, 400),
            font(dpi, 14, 700),
            font(dpi, 25, 800),
        ]);
        self.position_controls(dpi);
        let options = self.child(OPTIONS);
        SendMessageW(options, WM_SETFONT, self.fonts.get()[1] as usize, 0);
        SendMessageW(
            options,
            LB_SETITEMHEIGHT,
            0,
            px(OPTION_HEIGHT, dpi) as isize,
        );
        for font in old {
            DeleteObject(font);
        }
        InvalidateRect(hwnd, null(), 0);
    }

    fn compact(&self) -> bool {
        self.rows.borrow().len() < VISIBLE_ROWS
    }

    unsafe fn position_controls(&self, dpi: u32) {
        let compact = self.compact();
        for id in 0..OPTIONS {
            let r = control_rect(id, compact);
            MoveWindow(
                self.child(id),
                px(r.left, dpi),
                px(r.top, dpi),
                px(r.right - r.left, dpi),
                px(r.bottom - r.top, dpi),
                1,
            );
        }
    }

    fn picker_code(&self) -> Option<String> {
        let index = *self.choices.borrow().get(self.picker_row.get())?;
        Some(self.model.borrow().languages.get(index)?.0.clone())
    }

    unsafe fn sync(&self, hwnd: HWND, rebuild: bool, previous: Option<&str>) {
        if rebuild {
            self.close_popup(true);
            let was_compact = self.compact();
            let model = self.model.borrow();
            let rows: Vec<_> = model
                .selected
                .iter()
                .filter_map(|code| model.languages.iter().position(|(key, _)| key == code))
                .collect();
            let choices: Vec<_> = (0..model.languages.len())
                .filter(|&i| !model.selected.contains(&model.languages[i].0))
                .collect();
            let preferred = previous.or(if rows.is_empty() { Some("en") } else { None });
            self.picker_row.set(
                choices
                    .iter()
                    .position(|&i| Some(model.languages[i].0.as_str()) == preferred)
                    .unwrap_or(0),
            );
            self.first_row.set(
                self.first_row
                    .get()
                    .min(rows.len().saturating_sub(VISIBLE_ROWS)),
            );
            *self.rows.borrow_mut() = rows;
            *self.choices.borrow_mut() = choices;
            drop(model);
            if was_compact != self.compact() || IsWindowVisible(hwnd) == 0 {
                let dpi = self.dpi.get();
                let height = HEIGHT - if self.compact() { ROW_SAVING } else { 0 };
                SetWindowPos(
                    hwnd,
                    null_mut(),
                    0,
                    0,
                    px(WIDTH, dpi),
                    px(height, dpi),
                    SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE,
                );
                self.position_controls(dpi);
            }
        }
        let (auto, captions, busy, limit) = {
            let m = self.model.borrow();
            (m.auto, m.live_captions, m.busy, m.limit)
        };
        for (id, label, on) in [
            (AUTO, "Start automatically", auto),
            (CAPTIONS, "Live captions", captions),
        ] {
            window_label(
                self.child(id),
                &format!("{label}: {}", if on { "On" } else { "Off" }),
            );
        }
        let choice = self
            .option_label(PICKER, self.picker_row.get())
            .unwrap_or_else(|| "No languages available".into());
        window_label(
            self.child(PICKER),
            &format!("Available languages: {choice}"),
        );
        let label = self
            .option_label(LIMIT, Self::limit_row(limit))
            .unwrap_or_default();
        window_label(self.child(LIMIT), &format!("Recording limit: {label}"));
        EnableWindow(
            self.child(PICKER),
            (!self.choices.borrow().is_empty()) as BOOL,
        );
        EnableWindow(
            self.child(ADD),
            (!busy && !self.choices.borrow().is_empty()) as BOOL,
        );
        self.sync_rows(hwnd);
        for id in PICKER..OPTIONS {
            ShowWindow(self.child(id), SW_SHOWNA);
            InvalidateRect(self.child(id), null(), 0);
        }
    }

    unsafe fn sync_rows(&self, hwnd: HWND) {
        let rows = self.rows.borrow();
        let model = self.model.borrow();
        let first = self.first_row.get();
        for slot in 0..VISIBLE_ROWS {
            let select = self.child(SELECT + 2 * slot);
            let remove = self.child(REMOVE + 2 * slot);
            let entry = rows.get(first + slot).map(|&i| &model.languages[i]);
            if let Some((_, label)) = entry {
                window_label(select, &format!("Select {label}"));
                window_label(remove, &format!("Remove {label}"));
            }
            if (GetFocus() == select && entry.is_none())
                || (GetFocus() == remove && entry.is_none())
            {
                SetFocus(if entry.is_some() {
                    remove
                } else {
                    self.child(PICKER)
                });
            }
            ShowWindow(select, if entry.is_some() { SW_SHOWNA } else { SW_HIDE });
            ShowWindow(remove, if entry.is_some() { SW_SHOWNA } else { SW_HIDE });
            InvalidateRect(select, null(), 0);
            InvalidateRect(remove, null(), 0);
        }
        let scrollable = rows.len() > VISIBLE_ROWS;
        for (id, enabled) in [(BACK, first > 0), (NEXT, first + VISIBLE_ROWS < rows.len())] {
            let child = self.child(id);
            if GetFocus() == child && !enabled {
                SetFocus(self.child(if scrollable {
                    if id == BACK {
                        NEXT
                    } else {
                        BACK
                    }
                } else if rows.is_empty() {
                    PICKER
                } else {
                    REMOVE
                }));
            }
            EnableWindow(child, enabled as BOOL);
            ShowWindow(child, if scrollable { SW_SHOWNA } else { SW_HIDE });
            InvalidateRect(child, null(), 0);
        }
        InvalidateRect(hwnd, null(), 0);
    }

    unsafe fn scroll_rows(&self, hwnd: HWND, delta: i32) {
        let last = self.rows.borrow().len().saturating_sub(VISIBLE_ROWS);
        let next = (self.first_row.get() as i32 + delta).clamp(0, last as i32) as usize;
        if next != self.first_row.replace(next) {
            self.sync_rows(hwnd);
        }
    }

    fn limit_row(limit: RecordingLimit) -> usize {
        RecordingLimit::OPTIONS
            .iter()
            .position(|&(value, _)| value == limit)
            .unwrap_or(0)
    }

    fn option_label(&self, id: usize, row: usize) -> Option<String> {
        if id == LIMIT {
            Some(RecordingLimit::OPTIONS.get(row)?.1.to_owned())
        } else {
            let i = *self.choices.borrow().get(row)?;
            Some(self.model.borrow().languages.get(i)?.1.clone())
        }
    }

    fn option_selection(&self, id: usize) -> usize {
        if id == PICKER {
            self.picker_row.get()
        } else {
            Self::limit_row(self.model.borrow().limit)
        }
    }

    unsafe fn open_popup(&self, id: usize) {
        let count = if id == PICKER {
            self.choices.borrow().len()
        } else {
            RecordingLimit::OPTIONS.len()
        };
        if count == 0 || self.popup.get().is_some() {
            return;
        }
        let options = self.child(OPTIONS);
        let dpi = self.dpi.get();
        self.popup.set(Some(id));
        SendMessageW(options, WM_SETREDRAW, 0, 0);
        SendMessageW(options, LB_RESETCONTENT, 0, 0);
        for row in 0..count {
            if let Some(label) = self.option_label(id, row) {
                SendMessageW(options, LB_ADDSTRING, 0, wide(&label).as_ptr() as isize);
            }
        }
        let anchor = control_rect(id, self.compact());
        let rows = count.min(5);
        let height = rows as i32 * px(OPTION_HEIGHT, dpi);
        let dc = GetDC(options);
        let mut width = px((anchor.right - anchor.left).max(140), dpi);
        if !dc.is_null() {
            for row in 0..count {
                if let Some(label) = self.option_label(id, row) {
                    width = width.max(text_width(dc, &label, self.fonts.get()[1]) + px(54, dpi));
                }
            }
            ReleaseDC(options, dc);
        }
        width = width.min(px(381, dpi));
        let x = px(
            if id == LIMIT {
                anchor.right
            } else {
                anchor.left
            },
            dpi,
        ) - if id == LIMIT { width } else { 0 };
        let below = px(anchor.bottom + 5, dpi);
        let center_height = HEIGHT - if self.compact() { ROW_SAVING } else { 0 };
        let y = if below + height > px(center_height - 14, dpi) {
            px(anchor.top - 5, dpi) - height
        } else {
            below
        };
        SetWindowPos(options, HWND_TOP, x, y, width, height, SWP_NOACTIVATE);
        round_region(options, width, height, px(28, dpi));
        let selected = self.option_selection(id);
        SendMessageW(options, LB_SETCURSEL, selected, 0);
        SendMessageW(
            options,
            LB_SETTOPINDEX,
            selected.saturating_sub(rows / 2).min(count - rows),
            0,
        );
        SendMessageW(options, WM_SETREDRAW, 1, 0);
        ShowWindow(options, SW_SHOWNA);
        SetFocus(options);
        InvalidateRect(options, null(), 1);
        InvalidateRect(self.child(id), null(), 0);
    }

    unsafe fn close_popup(&self, restore: bool) {
        if let Some(id) = self.popup.replace(None) {
            self.popup_hover.set(None);
            if restore && GetFocus() == self.child(OPTIONS) {
                SetFocus(self.child(id));
            }
            ShowWindow(self.child(OPTIONS), SW_HIDE);
            InvalidateRect(GetParent(self.child(id)), null(), 0);
            InvalidateRect(self.child(id), null(), 0);
        }
    }

    unsafe fn commit_option(&self) {
        let Some(id) = self.popup.get() else { return };
        let row = SendMessageW(self.child(OPTIONS), LB_GETCURSEL, 0, 0) as usize;
        self.close_popup(true);
        if let Some(label) = self.option_label(id, row) {
            if id == PICKER {
                self.picker_row.set(row);
                window_label(self.child(PICKER), &format!("Available languages: {label}"));
            } else if row != self.option_selection(LIMIT) {
                send(self.owner, 10, row);
            }
        }
    }

    unsafe fn command(&self, hwnd: HWND, id: usize, notice: u32) {
        if id == OPTIONS {
            if notice == LBN_KILLFOCUS {
                self.close_popup(false);
            }
            return;
        }
        if notice != BN_CLICKED {
            return;
        }
        match id {
            BACK => self.scroll_rows(hwnd, -1),
            NEXT => self.scroll_rows(hwnd, 1),
            SELECT..=5 => {
                if let Some(&index) = self
                    .rows
                    .borrow()
                    .get(self.first_row.get() + (id - SELECT) / 2)
                {
                    send(
                        self.owner,
                        if (id - SELECT) % 2 == 0 { 4 } else { 5 },
                        index,
                    );
                }
            }
            PICKER | LIMIT => self.open_popup(id),
            ADD if !self.model.borrow().busy => {
                if let Some(&index) = self.choices.borrow().get(self.picker_row.get()) {
                    send(self.owner, 4, index);
                }
            }
            AUTO => send(self.owner, 6, 0),
            CAPTIONS => send(self.owner, 9, (!self.model.borrow().live_captions) as usize),
            QUIT => send(self.owner, 7, 0),
            CLOSE => {
                SendMessageW(hwnd, WM_CLOSE, 0, 0);
            }
            _ => {}
        }
    }

    unsafe fn setting_label(&self, dc: HDC, label: &str, bounds: RECT) {
        text(dc, label, bounds, self.fonts.get()[2], WHITE, SINGLE);
    }

    unsafe fn paint(&self, hwnd: HWND) {
        let dpi = self.dpi.get();
        let model = self.model.borrow();
        let rows = self.rows.borrow();
        let shift = if rows.len() < VISIBLE_ROWS {
            ROW_SAVING
        } else {
            0
        };
        let [small, regular, strong, heading] = self.fonts.get();
        paint(hwnd, |dc, bounds| {
            box_fill(dc, bounds, 0, BG);
            let r = |x, y, w, h| scaled(x, y, w, h, dpi);
            let fill =
                |x, y, w, h, radius, color| box_fill(dc, r(x, y, w, h), px(radius * 2, dpi), color);
            fill(24, 26, 40, 40, 12, LIME);
            for (x, y, h) in [
                (31, 44, 5),
                (37, 40, 13),
                (43, 34, 24),
                (48, 40, 13),
                (54, 43, 7),
            ] {
                fill(x, y, 3, h, 2, PILL);
            }
            text(dc, "TinyFlow", r(74, 23, 310, 30), heading, WHITE, SINGLE);
            text(
                dc,
                "Offline dictation",
                r(75, 54, 310, 16),
                small,
                MUTED,
                SINGLE,
            );
            text(
                dc,
                "Language models",
                r(24, 87, 409, 21),
                strong,
                WHITE,
                SINGLE,
            );
            fill(24, 124, 409, 185 - shift, 16, CARD);
            text(
                dc,
                "Selected languages",
                r(38, 137, 230, 18),
                small,
                MUTED,
                SINGLE,
            );
            if rows.is_empty() {
                text(
                    dc,
                    "Add a language to get started.",
                    r(38, 164, 381, 39),
                    regular,
                    MUTED,
                    SINGLE,
                );
            }
            let first = self.first_row.get();
            if rows.len() > VISIBLE_ROWS {
                text(
                    dc,
                    &format!("{}/{}", first + 1, rows.len()),
                    r(352, 133, 60, 26),
                    small,
                    MUTED,
                    SINGLE | DT_CENTER,
                );
            }
            fill(24, 327 - shift, 409, 175, 16, CARD);
            self.setting_label(dc, "Recording limit", r(38, 409 - shift, 220, 38));
            let shortcut_width =
                (text_width(dc, &model.shortcut, strong) + px(20, dpi)).min(px(198, dpi));
            let shortcut = rect(
                px(419, dpi) - shortcut_width,
                px(459 - shift, dpi),
                shortcut_width,
                px(29, dpi),
            );
            let mut label = r(38, 459 - shift, 381, 29);
            label.right = shortcut.left - px(12, dpi);
            self.setting_label(dc, "Start or finish dictation", label);
            box_fill(dc, shortcut, px(14, dpi), BUTTON);
            text(
                dc,
                &model.shortcut,
                shortcut,
                strong,
                WHITE,
                SINGLE | DT_CENTER,
            );
            let status = if model.status.is_empty() && model.busy {
                "Downloading…"
            } else {
                &model.status
            };
            text(
                dc,
                status,
                r(24, 521 - shift, 274, 39),
                small,
                MUTED,
                DT_WORDBREAK | DT_END_ELLIPSIS,
            );
        });
    }

    unsafe fn draw_button(&self, item: &DRAWITEMSTRUCT, id: usize) {
        let dpi = self.dpi.get();
        let dc = item.hDC;
        let bounds = item.rcItem;
        let w = bounds.right;
        let h = bounds.bottom;
        let [_, _, strong, _] = self.fonts.get();
        let disabled = IsWindowEnabled(item.hwndItem) == 0;
        let pressed = item.itemState & ODS_SELECTED != 0;
        let hot = self.hover.get() == Some(id) && !disabled;
        let open = self.popup.get() == Some(id);
        let backdrop = if id == QUIT || id == CLOSE { BG } else { CARD };
        box_fill(dc, bounds, 0, backdrop);
        let surface = match id {
            CLOSE | QUIT => Some(if pressed {
                rgb(168, 36, 48)
            } else if hot {
                rgb(218, 57, 69)
            } else {
                rgb(200, 50, 62)
            }),
            ADD if !disabled => Some(if pressed {
                rgb(189, 221, 108)
            } else if hot {
                rgb(231, 255, 174)
            } else {
                LIME
            }),
            PICKER | LIMIT | ADD => Some(if pressed {
                BORDER
            } else if hot || open {
                HOVER
            } else {
                BUTTON
            }),
            AUTO | CAPTIONS if pressed || hot => Some(rgb(43, 45, 40)),
            SELECT..=5 => Some(if pressed {
                BORDER
            } else if hot {
                HOVER
            } else {
                rgb(42, 44, 40)
            }),
            _ if pressed => Some(BORDER),
            _ if hot => Some(BUTTON),
            _ => None,
        };
        if let Some(color) = surface {
            let diameter = if matches!(id, LIMIT | CLOSE | QUIT) {
                h
            } else {
                px(20, dpi)
            };
            box_fill(dc, bounds, diameter, color);
        }
        let ink = if matches!(id, CLOSE | QUIT) {
            rgb(255, 255, 255)
        } else if id == ADD && !disabled {
            PILL
        } else if disabled {
            DIM
        } else {
            WHITE
        };
        match id {
            AUTO | CAPTIONS => {
                let model = self.model.borrow();
                let (label, on) = if id == AUTO {
                    ("Start automatically", model.auto)
                } else {
                    ("Live captions", model.live_captions)
                };
                self.setting_label(dc, label, rect(0, 0, w - px(54, dpi), h));
                let x = w - px(44, dpi);
                let cy = h / 2;
                box_fill(
                    dc,
                    rect(x, cy - px(11, dpi), px(44, dpi), px(22, dpi)),
                    px(22, dpi),
                    if on { LIME } else { BORDER },
                );
                box_fill(
                    dc,
                    rect(
                        x + if on { px(21, dpi) } else { -px(1, dpi) },
                        cy - px(12, dpi),
                        px(24, dpi),
                        px(24, dpi),
                    ),
                    px(24, dpi),
                    if on { PILL } else { WHITE },
                );
            }
            PICKER | LIMIT => {
                let label = self
                    .option_label(id, self.option_selection(id))
                    .unwrap_or_else(|| "No languages available".into());
                text(
                    dc,
                    &label,
                    rect(px(14, dpi), 0, w - px(43, dpi), h),
                    strong,
                    ink,
                    SINGLE,
                );
                let x = if id == LIMIT { 113 } else { 170 };
                stroke(
                    dc,
                    &if open {
                        [(x - 4, 21), (x, 17), (x + 4, 21)]
                    } else {
                        [(x - 4, 17), (x, 21), (x + 4, 17)]
                    },
                    dpi,
                    ink,
                );
            }
            SELECT | 4 => {
                let rows = self.rows.borrow();
                let model = self.model.borrow();
                if let Some(&index) = rows.get(self.first_row.get() + (id - SELECT) / 2) {
                    let (code, label) = &model.languages[index];
                    let active = code == &model.current;
                    text(
                        dc,
                        label,
                        rect(px(10, dpi), 0, w - px(90, dpi), h),
                        self.fonts.get()[1],
                        WHITE,
                        SINGLE,
                    );
                    if active {
                        let badge = rect(
                            w - px(66, dpi),
                            (h - px(24, dpi)) / 2,
                            px(62, dpi),
                            px(24, dpi),
                        );
                        box_fill(dc, badge, px(24, dpi), BUTTON);
                        text(
                            dc,
                            "Active",
                            badge,
                            self.fonts.get()[0],
                            LIME,
                            SINGLE | DT_CENTER,
                        );
                    }
                }
            }
            REMOVE | 5 => {
                stroke(dc, &[(13, 15), (25, 15)], dpi, MUTED);
                stroke(dc, &[(16, 13), (22, 13)], dpi, MUTED);
                stroke(dc, &[(14, 17), (15, 25), (23, 25), (24, 17)], dpi, MUTED);
                stroke(dc, &[(18, 18), (18, 22)], dpi, MUTED);
                stroke(dc, &[(21, 18), (21, 22)], dpi, MUTED);
            }
            CLOSE => {
                stroke(dc, &[(11, 11), (20, 20)], dpi, ink);
                stroke(dc, &[(19, 11), (10, 20)], dpi, ink);
            }
            BACK | NEXT => {
                let sign = if id == BACK { -1 } else { 1 };
                stroke(
                    dc,
                    &[(15 - 2 * sign, 9), (15 + 2 * sign, 13), (15 - 2 * sign, 17)],
                    dpi,
                    if disabled { DIM } else { MUTED },
                );
            }
            _ => {
                let label = match id {
                    ADD => "Add / download",
                    QUIT => "Quit TinyFlow",
                    _ => "Select",
                };
                text(
                    dc,
                    label,
                    bounds,
                    strong,
                    if matches!(id, SELECT | 4) && !hot {
                        MUTED
                    } else {
                        ink
                    },
                    SINGLE | DT_CENTER,
                );
            }
        }
        if item.itemState & ODS_FOCUS != 0
            && SendMessageW(item.hwndItem, WM_QUERYUISTATE, 0, 0) & UISF_HIDEFOCUS as isize == 0
        {
            focus_outline(dc, bounds, dpi, if id == ADD { PILL } else { LIME });
        }
    }

    unsafe fn draw_option(&self, item: &DRAWITEMSTRUCT) {
        let Some(id) = self.popup.get() else { return };
        let row = item.itemID as usize;
        let Some(label) = self.option_label(id, row) else {
            return;
        };
        let dpi = self.dpi.get();
        let r = item.rcItem;
        let dc = item.hDC;
        let count = SendMessageW(item.hwndItem, LB_GETCOUNT, 0, 0) as i32;
        let mut bounds = rect(0, 0, 0, 0);
        GetClientRect(item.hwndItem, &mut bounds);
        let scrolling = count > bounds.bottom / px(OPTION_HEIGHT, dpi);
        let selected = self.option_selection(id) == row;
        let highlighted = item.itemState & ODS_SELECTED != 0;
        box_fill(dc, r, 0, FLYOUT);
        let inner = rect(
            px(4, dpi),
            r.top + px(2, dpi),
            r.right - px(if scrolling { 15 } else { 8 }, dpi),
            r.bottom - r.top - px(4, dpi),
        );
        if highlighted || self.popup_hover.get() == Some(row) {
            box_fill(
                dc,
                inner,
                r.bottom - r.top - px(4, dpi),
                if highlighted { HOVER } else { BUTTON },
            );
        }
        text(
            dc,
            &label,
            rect(
                px(14, dpi),
                r.top,
                inner.right - px(36, dpi),
                r.bottom - r.top,
            ),
            self.fonts.get()[1],
            if selected { LIME } else { WHITE },
            SINGLE,
        );
        if selected {
            let x = inner.right - px(17, dpi);
            let y = r.top + (r.bottom - r.top) / 2;
            let points = [
                POINT {
                    x: x - px(5, dpi),
                    y,
                },
                POINT {
                    x: x - px(2, dpi),
                    y: y + px(3, dpi),
                },
                POINT {
                    x: x + px(4, dpi),
                    y: y - px(4, dpi),
                },
            ];
            let pen = CreatePen(PS_SOLID, px(2, dpi), LIME);
            let old = SelectObject(dc, pen);
            Polyline(dc, points.as_ptr(), points.len() as i32);
            SelectObject(dc, old);
            DeleteObject(pen);
        }
        if scrolling {
            let top = SendMessageW(item.hwndItem, LB_GETTOPINDEX, 0, 0) as i32;
            let visible = bounds.bottom / px(OPTION_HEIGHT, dpi);
            let track = bounds.bottom - px(12, dpi);
            let thumb = (track * visible / count).max(px(18, dpi));
            let y = px(6, dpi) + (track - thumb) * top / (count - visible);
            let saved = SaveDC(dc);
            IntersectClipRect(dc, r.left, r.top, r.right, r.bottom);
            box_fill(
                dc,
                rect(r.right - px(7, dpi), y, px(3, dpi), thumb),
                px(3, dpi),
                MUTED,
            );
            RestoreDC(dc, saved);
        }
    }
}

impl Overlay {
    fn caption_visible(&self) -> bool {
        !self.caption.borrow().is_empty() && self.recovery.get().is_none()
    }

    unsafe fn place(&self, hwnd: HWND, work: &RECT) {
        let dpi = dpi(hwnd);
        self.dpi.set(dpi);
        if self.recovery.get().is_some() {
            let dc = GetDC(hwnd);
            if !dc.is_null() {
                let face = font(dpi, 15, 650);
                let discard =
                    (text_width(dc, RECOVERY_DISCARD, face) + px(32, dpi)) * 96 / dpi as i32;
                let keep = (text_width(dc, RECOVERY_KEEP, face) + px(32, dpi)) * 96 / dpi as i32;
                let extra = (PANEL_W - 32 - discard - keep).max(0);
                self.recovery_widths
                    .set((discard + extra / 2, keep + extra - extra / 2));
                DeleteObject(face);
                ReleaseDC(hwnd, dc);
            }
        }
        let (width, height) = if self.recovery.get().is_some() {
            (PANEL_W, RECOVERY_H)
        } else if self.caption_visible() {
            (PANEL_W, CAPTION_H + PILL_H)
        } else {
            (PILL_W, PILL_H)
        };
        position(
            hwnd,
            px(width, dpi),
            px(height, dpi),
            work,
            Some(px(28, dpi)),
        );
        pill_region(hwnd, dpi);
    }

    fn action(&self, action: usize) -> usize {
        match action {
            2 => 2,
            3 if self.can_switch.get() && !self.processing.get() => 3,
            1 if !self.processing.get() => 1,
            _ => 0,
        }
    }

    fn hit(&self, lparam: LPARAM) -> usize {
        let mut x = lparam as i16 as i32;
        let mut y = (lparam >> 16) as i16 as i32;
        let dpi = self.dpi.get();
        if self.recovery.get().is_some() {
            let (discard, keep) = self.recovery_widths.get();
            if (px(49, dpi)..px(84, dpi)).contains(&y) {
                if (px(12, dpi)..px(12 + discard, dpi)).contains(&x) {
                    return 2;
                }
                if (px(20 + discard, dpi)..px(20 + discard + keep, dpi)).contains(&x) {
                    return 11;
                }
            }
            return 0;
        }
        if self.caption_visible() {
            x -= px((PANEL_W - PILL_W) / 2, dpi);
            y -= px(CAPTION_H, dpi);
        }
        if y < px(6, dpi) || y >= px(46, dpi) {
            return 0;
        }
        for (left, right, action) in [(6, 46, 2), (144, 186, 3), (190, 230, 1)] {
            if x >= px(left, dpi) && x < px(right, dpi) {
                return self.action(action);
            }
        }
        0
    }

    unsafe fn paint(&self, hwnd: HWND) {
        let dpi = self.dpi.get();
        let code = self.code.borrow().clone();
        let caption = self.caption.borrow();
        let recovery = self.recovery.get();
        let processing = self.processing.get();
        let active = |id| self.hover.get() == id;
        let panel_rect = |x, y, w, h| scaled(x, y, w, h, dpi);
        let (left, top) = if caption.is_empty() {
            (0, 0)
        } else {
            ((PANEL_W - PILL_W) / 2, CAPTION_H)
        };
        let r = |x, y, w, h| panel_rect(x + left, y + top, w, h);
        paint(hwnd, |dc, bounds| {
            box_fill(dc, bounds, 0, BORDER);
            if let Some(message) = recovery {
                box_fill(
                    dc,
                    panel_rect(1, 1, PANEL_W - 2, RECOVERY_H - 2),
                    px(16, dpi),
                    PILL,
                );
                let face = font(dpi, 15, 650);
                text(
                    dc,
                    message,
                    panel_rect(12, 8, 368, 36),
                    face,
                    WHITE,
                    SINGLE | DT_CENTER,
                );
                let (discard, keep) = self.recovery_widths.get();
                for (x, width, id, label) in [
                    (12, discard, 2, RECOVERY_DISCARD),
                    (20 + discard, keep, 11, RECOVERY_KEEP),
                ] {
                    let button = panel_rect(x, 49, width, 35);
                    let color = if id == 11 {
                        if active(id) {
                            rgb(231, 255, 174)
                        } else {
                            LIME
                        }
                    } else if active(id) {
                        BORDER
                    } else {
                        BUTTON
                    };
                    box_fill(dc, button, px(8, dpi), color);
                    text(
                        dc,
                        label,
                        button,
                        face,
                        if id == 11 { PILL } else { WHITE },
                        SINGLE | DT_CENTER,
                    );
                }
                DeleteObject(face);
                return;
            }
            if caption.is_empty() {
                box_fill(dc, r(1, 1, 236, 50), px(50, dpi), PILL);
            } else {
                box_fill(
                    dc,
                    panel_rect(1, 1, PANEL_W - 2, CAPTION_H + PILL_H - 2),
                    px(16, dpi),
                    PILL,
                );
                let face = font(dpi, 16, 550);
                text(
                    dc,
                    &caption,
                    panel_rect(14, 9, PANEL_W - 28, CAPTION_H - 11),
                    face,
                    WHITE,
                    DT_WORDBREAK | DT_END_ELLIPSIS | DT_NOPREFIX,
                );
                DeleteObject(face);
            }
            if active(2) {
                box_fill(dc, r(6, 6, 40, 40), px(40, dpi), BUTTON);
            }
            if active(3) && self.action(3) != 0 {
                box_fill(dc, r(144, 6, 42, 40), px(40, dpi), BUTTON);
            }
            let confirm = if processing {
                BUTTON
            } else if active(1) {
                rgb(231, 255, 174)
            } else {
                LIME
            };
            box_fill(dc, r(190, 6, 40, 40), px(40, dpi), confirm);
            let face = font(dpi, 14, 700);
            text(
                dc,
                &code,
                r(144, 6, 42, 40),
                face,
                if self.action(3) != 0 { WHITE } else { DIM },
                SINGLE | DT_CENTER,
            );
            DeleteObject(face);
            let point = |x, y| (x + left, y + top);
            stroke(dc, &[point(21, 21), point(31, 31)], dpi, MUTED);
            stroke(dc, &[point(31, 21), point(21, 31)], dpi, MUTED);
            stroke(
                dc,
                &[point(202, 26), point(208, 31), point(218, 21)],
                dpi,
                if processing { DIM } else { PILL },
            );
            for i in 0..10 {
                let movement = (self.phase.get() + i as f32 * 0.75).sin().abs();
                let amount = if processing {
                    0.18 + 0.32 * movement
                } else {
                    0.08 + self.level.get() * (0.25 + 0.75 * movement)
                };
                let half = (2.0 + amount.min(1.0) * 13.0).round() as i32;
                box_fill(
                    dc,
                    r(54 + i * 9, 26 - half, 3, half * 2),
                    px(3, dpi),
                    if processing { LIME } else { WHITE },
                );
            }
        });
    }
}

unsafe extern "system" fn center_proc(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    if let Some(state) = state::<Center>(hwnd, msg, l) {
        match msg {
            WM_NCHITTEST => {
                let mut point = POINT {
                    x: l as i16 as i32,
                    y: (l >> 16) as i16 as i32,
                };
                ScreenToClient(hwnd, &mut point);
                let dpi = state.dpi.get();
                if (0..px(80, dpi)).contains(&point.y)
                    && (0..px(control_rect(CLOSE, state.compact()).left, dpi)).contains(&point.x)
                {
                    return HTCAPTION as LRESULT;
                }
            }
            WM_CLOSE => {
                state.close_popup(false);
                ShowWindow(hwnd, SW_HIDE);
                return 0;
            }
            WM_ERASEBKGND => return 1,
            WM_PAINT => {
                state.paint(hwnd);
                return 0;
            }
            WM_COMMAND if l != 0 => {
                state.command(hwnd, (w & 0xffff).wrapping_sub(100), (w >> 16) as u32);
                return 0;
            }
            WM_DRAWITEM if l != 0 => {
                let item = &*(l as *const DRAWITEMSTRUCT);
                let id = (item.CtlID as usize).wrapping_sub(100);
                if id == OPTIONS {
                    state.draw_option(item);
                } else if id < OPTIONS {
                    state.draw_button(item, id);
                }
                return 1;
            }
            WM_MEASUREITEM if l != 0 => {
                let item = &mut *(l as *mut MEASUREITEMSTRUCT);
                if item.CtlID as usize == 100 + OPTIONS {
                    item.itemHeight = px(OPTION_HEIGHT, state.dpi.get()) as u32;
                    return 1;
                }
            }
            WM_CTLCOLORLISTBOX | WM_CTLCOLORSTATIC => {
                SetTextColor(w as HDC, WHITE);
                SetBkColor(w as HDC, FLYOUT);
                return state.flyout_brush as LRESULT;
            }
            WM_MOUSEWHEEL => {
                let delta = ((w >> 16) as u16 as i16) as i32;
                state.scroll_rows(hwnd, if delta > 0 { -1 } else { 1 });
                return 0;
            }
            WM_DPICHANGED => {
                suggested(hwnd, l);
                state.layout(hwnd, (w & 0xffff) as u32);
                return 0;
            }
            _ => {}
        }
    }
    DefWindowProcW(hwnd, msg, w, l)
}

unsafe extern "system" fn center_control_proc(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
    id: usize,
    data: usize,
) -> LRESULT {
    let state = &*(data as *const Center);
    if msg == WM_NCDESTROY {
        RemoveWindowSubclass(hwnd, Some(center_control_proc), id);
        return DefSubclassProc(hwnd, msg, w, l);
    }
    if id == OPTIONS {
        match msg {
            WM_GETDLGCODE => return DLGC_WANTALLKEYS as LRESULT,
            WM_KEYDOWN if w as u32 == VK_TAB as u32 => {
                if let Some(anchor) = state.popup.get() {
                    let parent = GetParent(hwnd);
                    let backwards = GetKeyState(VK_SHIFT as i32) < 0;
                    state.close_popup(true);
                    let next = GetNextDlgTabItem(parent, state.child(anchor), backwards as BOOL);
                    if !next.is_null() {
                        SetFocus(next);
                    }
                }
                return 0;
            }
            WM_KEYDOWN if w as u32 == VK_RETURN as u32 => {
                state.commit_option();
                return 0;
            }
            WM_KEYDOWN if w as u32 == VK_ESCAPE as u32 => {
                state.close_popup(true);
                return 0;
            }
            WM_LBUTTONUP => {
                let result = DefSubclassProc(hwnd, msg, w, l);
                if state.popup.get().is_some() {
                    state.commit_option();
                }
                return result;
            }
            WM_MOUSEMOVE => {
                let hit = SendMessageW(hwnd, LB_ITEMFROMPOINT, 0, l);
                let row = if (hit as usize >> 16) == 0 {
                    Some(hit as usize & 0xffff)
                } else {
                    None
                };
                if state.popup_hover.replace(row) != row {
                    InvalidateRect(hwnd, null(), 0);
                }
                let mut track = TRACKMOUSEEVENT {
                    cbSize: size_of::<TRACKMOUSEEVENT>() as u32,
                    dwFlags: TME_LEAVE,
                    hwndTrack: hwnd,
                    dwHoverTime: 0,
                };
                TrackMouseEvent(&mut track);
            }
            WM_MOUSELEAVE => {
                state.popup_hover.set(None);
                InvalidateRect(hwnd, null(), 0);
            }
            WM_MOUSEWHEEL | WM_KEYDOWN => {
                let result = DefSubclassProc(hwnd, msg, w, l);
                InvalidateRect(hwnd, null(), 0);
                return result;
            }
            _ => {}
        }
    } else {
        match msg {
            WM_MOUSEMOVE => {
                if state.hover.replace(Some(id)) != Some(id) {
                    InvalidateRect(hwnd, null(), 0);
                }
                let mut track = TRACKMOUSEEVENT {
                    cbSize: size_of::<TRACKMOUSEEVENT>() as u32,
                    dwFlags: TME_LEAVE,
                    hwndTrack: hwnd,
                    dwHoverTime: 0,
                };
                TrackMouseEvent(&mut track);
            }
            WM_MOUSELEAVE => {
                if state.hover.get() == Some(id) {
                    state.hover.set(None);
                    InvalidateRect(hwnd, null(), 0);
                }
            }
            WM_MOUSEWHEEL => {
                let delta = ((w >> 16) as u16 as i16) as i32;
                state.scroll_rows(GetParent(hwnd), if delta > 0 { -1 } else { 1 });
                return 0;
            }
            _ => {}
        }
    }
    DefSubclassProc(hwnd, msg, w, l)
}

unsafe extern "system" fn overlay_proc(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    if let Some(state) = state::<Overlay>(hwnd, msg, l) {
        match msg {
            WM_MOUSEACTIVATE => return MA_NOACTIVATE as LRESULT,
            WM_ERASEBKGND => return 1,
            WM_PAINT => {
                state.paint(hwnd);
                return 0;
            }
            WM_TIMER if w == 1 => {
                state
                    .phase
                    .set((state.phase.get() + 0.22) % std::f32::consts::TAU);
                InvalidateRect(hwnd, null(), 0);
                return 0;
            }
            WM_MOUSEMOVE => {
                let hit = state.hit(l);
                if state.hover.replace(hit) != hit {
                    InvalidateRect(hwnd, null(), 0);
                }
                let mut track = TRACKMOUSEEVENT {
                    cbSize: size_of::<TRACKMOUSEEVENT>() as u32,
                    dwFlags: TME_LEAVE,
                    hwndTrack: hwnd,
                    dwHoverTime: 0,
                };
                TrackMouseEvent(&mut track);
                SetCursor(LoadCursorW(
                    null_mut(),
                    if hit != 0 { IDC_HAND } else { IDC_ARROW },
                ));
                return 0;
            }
            WM_MOUSELEAVE => {
                state.hover.set(0);
                state.pressed.set(0);
                InvalidateRect(hwnd, null(), 0);
                return 0;
            }
            WM_LBUTTONDOWN => {
                state.pressed.set(state.hit(l));
                return 0;
            }
            WM_LBUTTONUP => {
                let hit = state.hit(l);
                if state.pressed.replace(0) == hit && hit != 0 {
                    send(state.owner, hit, 0);
                }
                return 0;
            }
            WM_DPICHANGED => {
                state.dpi.set((w & 0xffff) as u32);
                suggested(hwnd, l);
                pill_region(hwnd, state.dpi.get());
                return 0;
            }
            WM_CLOSE => return 0,
            _ => {}
        }
    }
    DefWindowProcW(hwnd, msg, w, l)
}

unsafe fn state<'a, T>(hwnd: HWND, msg: u32, l: LPARAM) -> Option<&'a T> {
    if msg == WM_NCCREATE {
        SetWindowLongPtrW(
            hwnd,
            GWLP_USERDATA,
            (*(l as *const CREATESTRUCTW)).lpCreateParams as isize,
        );
    } else if msg == WM_NCDESTROY {
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
        return None;
    }
    (GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const T).as_ref()
}

unsafe fn register(name: *const u16, proc: WNDPROC, instance: HINSTANCE, icon: HICON) {
    let class = WNDCLASSW {
        lpfnWndProc: proc,
        hInstance: instance,
        hIcon: icon,
        hCursor: LoadCursorW(null_mut(), IDC_ARROW),
        lpszClassName: name,
        ..zeroed()
    };
    RegisterClassW(&class);
}

unsafe fn icon(instance: HINSTANCE) -> HICON {
    LoadIconW(instance, 1usize as *const u16)
}

unsafe fn create(
    class: *const u16,
    title: *const u16,
    style: u32,
    ex: u32,
    work: &RECT,
    width: i32,
    height: i32,
    data: *const c_void,
) -> HWND {
    CreateWindowExW(
        ex,
        class,
        title,
        style,
        work.left + (work.right - work.left) / 2,
        work.top + (work.bottom - work.top) / 2,
        width,
        height,
        null_mut(),
        null_mut(),
        GetModuleHandleW(null()),
        data,
    )
}

// Keep PMv2 local to our operations; the owner retains its original DPI awareness.
struct DpiScope(isize);
impl DpiScope {
    unsafe fn enter() -> Self {
        Self(SetThreadDpiAwarenessContext(-4))
    }
}
impl Drop for DpiScope {
    fn drop(&mut self) {
        if self.0 != 0 {
            unsafe { SetThreadDpiAwarenessContext(self.0) };
        }
    }
}

unsafe fn active_work_area() -> RECT {
    let foreground = GetForegroundWindow();
    let mut cursor = POINT { x: 0, y: 0 };
    let monitor = if foreground.is_null() {
        GetCursorPos(&mut cursor);
        MonitorFromPoint(cursor, MONITOR_DEFAULTTONEAREST)
    } else {
        MonitorFromWindow(foreground, MONITOR_DEFAULTTONEAREST)
    };
    work_area(monitor)
}

unsafe fn work_area(monitor: HMONITOR) -> RECT {
    let mut info: MONITORINFO = zeroed();
    info.cbSize = size_of::<MONITORINFO>() as u32;
    if GetMonitorInfoW(monitor, &mut info) != 0 {
        info.rcWork
    } else {
        rect(
            0,
            0,
            GetSystemMetrics(SM_CXSCREEN),
            GetSystemMetrics(SM_CYSCREEN),
        )
    }
}

unsafe fn position(hwnd: HWND, width: i32, height: i32, work: &RECT, bottom: Option<i32>) {
    let x = work.left + ((work.right - work.left - width) / 2).max(0);
    let y = if let Some(margin) = bottom {
        (work.bottom - height - margin).max(work.top)
    } else {
        work.top + ((work.bottom - work.top - height) / 2).max(0)
    };
    SetWindowPos(
        hwnd,
        if bottom.is_some() {
            HWND_TOPMOST
        } else {
            HWND_TOP
        },
        x,
        y,
        width,
        height,
        SWP_NOACTIVATE,
    );
}

unsafe fn suggested(hwnd: HWND, l: LPARAM) {
    let r = &*(l as *const RECT);
    SetWindowPos(
        hwnd,
        null_mut(),
        r.left,
        r.top,
        r.right - r.left,
        r.bottom - r.top,
        SWP_NOACTIVATE | SWP_NOZORDER,
    );
}

unsafe fn window_label(hwnd: HWND, label: &str) {
    SetWindowTextW(hwnd, wide(label).as_ptr());
}

unsafe fn round_region(hwnd: HWND, width: i32, height: i32, radius: i32) {
    let region = CreateRoundRectRgn(0, 0, width + 1, height + 1, radius, radius);
    if !region.is_null() && SetWindowRgn(hwnd, region, 1) == 0 {
        DeleteObject(region);
    }
}

unsafe fn text_width(dc: HDC, value: &str, face: HFONT) -> i32 {
    let old = SelectObject(dc, face);
    let mut size: SIZE = zeroed();
    let value: Vec<u16> = value.encode_utf16().collect();
    GetTextExtentPoint32W(dc, value.as_ptr(), value.len() as i32, &mut size);
    SelectObject(dc, old);
    size.cx
}

unsafe fn focus_outline(dc: HDC, r: RECT, dpi: u32, color: u32) {
    let pen = CreatePen(PS_SOLID, px(1, dpi), color);
    let old_pen = SelectObject(dc, pen);
    let old_brush = SelectObject(dc, GetStockObject(NULL_BRUSH));
    RoundRect(
        dc,
        r.left + px(1, dpi),
        r.top + px(1, dpi),
        r.right - px(1, dpi),
        r.bottom - px(1, dpi),
        px(16, dpi),
        px(16, dpi),
    );
    SelectObject(dc, old_brush);
    SelectObject(dc, old_pen);
    DeleteObject(pen);
}

unsafe fn pill_region(hwnd: HWND, dpi: u32) {
    let mut r = rect(0, 0, 0, 0);
    GetClientRect(hwnd, &mut r);
    if r.right > 0 && r.bottom > 0 {
        let radius = if r.bottom > px(PILL_H, dpi) {
            px(18, dpi)
        } else {
            r.bottom
        };
        let region = CreateRoundRectRgn(0, 0, r.right + 1, r.bottom + 1, radius, radius);
        if !region.is_null() && SetWindowRgn(hwnd, region, 1) == 0 {
            DeleteObject(region);
        }
    }
}

unsafe fn send(owner: HWND, action: usize, index: usize) {
    PostMessageW(owner, ACTION, action, index as isize);
}

unsafe fn dpi(hwnd: HWND) -> u32 {
    GetDpiForWindow(hwnd).max(96)
}
fn px(value: i32, dpi: u32) -> i32 {
    (value * dpi as i32 + 48) / 96
}
fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain([0]).collect()
}
const fn rgb(r: u32, g: u32, b: u32) -> u32 {
    r | (g << 8) | (b << 16)
}
fn rect(x: i32, y: i32, w: i32, h: i32) -> RECT {
    RECT {
        left: x,
        top: y,
        right: x + w,
        bottom: y + h,
    }
}
fn scaled(x: i32, y: i32, w: i32, h: i32, dpi: u32) -> RECT {
    rect(px(x, dpi), px(y, dpi), px(w, dpi), px(h, dpi))
}

unsafe fn font(dpi: u32, height: i32, weight: i32) -> HFONT {
    CreateFontW(
        -px(height, dpi),
        0,
        0,
        0,
        weight,
        0,
        0,
        0,
        DEFAULT_CHARSET as u32,
        0,
        0,
        CLEARTYPE_QUALITY as u32,
        0,
        w!("Segoe UI"),
    )
}

const SINGLE: u32 = DT_SINGLELINE | DT_VCENTER | DT_END_ELLIPSIS;

unsafe fn text(dc: HDC, value: &str, mut r: RECT, font: HFONT, color: u32, flags: u32) {
    let old = if font.is_null() {
        null_mut()
    } else {
        SelectObject(dc, font)
    };
    SetBkMode(dc, TRANSPARENT as i32);
    SetTextColor(dc, color);
    DrawTextW(dc, wide(value).as_ptr(), -1, &mut r, flags | DT_NOPREFIX);
    if !old.is_null() {
        SelectObject(dc, old);
    }
}

unsafe fn box_fill(dc: HDC, r: RECT, radius: i32, color: u32) {
    let brush = CreateSolidBrush(color);
    if radius == 0 {
        FillRect(dc, &r, brush);
    } else {
        let old_brush = SelectObject(dc, brush);
        let old_pen = SelectObject(dc, GetStockObject(NULL_PEN));
        RoundRect(dc, r.left, r.top, r.right, r.bottom, radius, radius);
        SelectObject(dc, old_pen);
        SelectObject(dc, old_brush);
    }
    DeleteObject(brush);
}

unsafe fn stroke(dc: HDC, points: &[(i32, i32)], dpi: u32, color: u32) {
    let points: Vec<_> = points
        .iter()
        .map(|&(x, y)| POINT {
            x: px(x, dpi),
            y: px(y, dpi),
        })
        .collect();
    let pen = CreatePen(PS_SOLID, px(2, dpi), color);
    let old = SelectObject(dc, pen);
    Polyline(dc, points.as_ptr(), points.len() as i32);
    SelectObject(dc, old);
    DeleteObject(pen);
}

unsafe fn paint(hwnd: HWND, draw: impl FnOnce(HDC, RECT)) {
    let mut ps: PAINTSTRUCT = zeroed();
    let dc = BeginPaint(hwnd, &mut ps);
    let mut bounds = rect(0, 0, 0, 0);
    GetClientRect(hwnd, &mut bounds);
    if !dc.is_null() && bounds.right > 0 && bounds.bottom > 0 {
        let buffer = CreateCompatibleDC(dc);
        let bitmap = if buffer.is_null() {
            null_mut()
        } else {
            CreateCompatibleBitmap(dc, bounds.right, bounds.bottom)
        };
        if bitmap.is_null() {
            draw(dc, bounds);
        } else {
            let old = SelectObject(buffer, bitmap);
            draw(buffer, bounds);
            BitBlt(dc, 0, 0, bounds.right, bounds.bottom, buffer, 0, 0, SRCCOPY);
            SelectObject(buffer, old);
            DeleteObject(bitmap);
        }
        if !buffer.is_null() {
            DeleteDC(buffer);
        }
    }
    EndPaint(hwnd, &ps);
}
