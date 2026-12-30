#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

//! Zordyx Client — a Rust desktop shell for selecting an open Minecraft window
//! and injecting the placeholder overlay agent into Minecraft: Java Edition.
//!
//! The injected overlay only draws a draggable placeholder GUI; it adds no
//! mods, cheats, or gameplay changes.

mod injector;
mod minecraft;
mod profile;

use std::sync::Arc;
use std::time::{Duration, Instant};

use eframe::egui::{
    self, pos2, vec2, Align, Align2, CentralPanel, Color32, Context, CornerRadius, CursorIcon,
    FontData, FontDefinitions, FontFamily, FontId, Frame, Label, Layout, Margin, Painter, Pos2,
    Rect, Response, RichText, ScrollArea, Sense, Shape, Stroke, StrokeKind, TopBottomPanel, Ui,
    UiBuilder, ViewportBuilder, ViewportCommand,
};
use minecraft::{detect_minecraft_windows, Edition, MinecraftWindow};

const APP_NAME: &str = "Zordyx Client";
const WINDOW_WIDTH: f32 = 1000.0;
const WINDOW_HEIGHT: f32 = 700.0;
const TITLEBAR_HEIGHT: f32 = 46.0;
const FOOTER_HEIGHT: f32 = 32.0;
const RIGHT_PANEL_WIDTH: f32 = 320.0;
const SCAN_INTERVAL: Duration = Duration::from_secs(1);

mod colors {
    use eframe::egui::Color32;

    pub const BG: Color32 = Color32::from_rgb(13, 15, 20);
    pub const TITLE_BG: Color32 = Color32::from_rgb(10, 12, 16);
    pub const PANEL: Color32 = Color32::from_rgb(20, 24, 33);
    pub const PANEL_LIGHT: Color32 = Color32::from_rgb(28, 33, 45);
    pub const CARD: Color32 = Color32::from_rgb(25, 29, 40);
    pub const CARD_HOVER: Color32 = Color32::from_rgb(31, 36, 50);
    pub const CARD_SELECTED: Color32 = Color32::from_rgb(32, 27, 54);
    pub const ICON_BG: Color32 = Color32::from_rgb(29, 34, 46);

    pub const BORDER_SUBTLE: Color32 = Color32::from_rgb(31, 36, 48);
    pub const BORDER: Color32 = Color32::from_rgb(39, 45, 59);
    pub const BORDER_LIGHT: Color32 = Color32::from_rgb(64, 72, 92);

    pub const ACCENT: Color32 = Color32::from_rgb(124, 92, 255);
    pub const ACCENT_HOVER: Color32 = Color32::from_rgb(143, 115, 255);
    pub const ACCENT_PRESSED: Color32 = Color32::from_rgb(104, 74, 232);
    pub const ACCENT_LIGHT: Color32 = Color32::from_rgb(190, 176, 255);
    pub const ACCENT_SOFT: Color32 = Color32::from_rgb(42, 35, 72);
    pub const ACCENT_BORDER: Color32 = Color32::from_rgb(96, 76, 180);

    pub const BUTTON_ACTIVE: Color32 = Color32::from_rgb(36, 42, 57);
    pub const DISABLED_BG: Color32 = Color32::from_rgb(31, 35, 46);

    pub const TEXT: Color32 = Color32::from_rgb(242, 244, 248);
    pub const TEXT_MUTED: Color32 = Color32::from_rgb(154, 163, 181);
    pub const TEXT_DIM: Color32 = Color32::from_rgb(108, 117, 137);

    pub const GREEN: Color32 = Color32::from_rgb(54, 211, 153);
    pub const GREEN_SOFT: Color32 = Color32::from_rgb(22, 54, 46);
    pub const GREEN_BORDER: Color32 = Color32::from_rgb(38, 101, 80);

    pub const AMBER: Color32 = Color32::from_rgb(245, 183, 79);
    pub const AMBER_TEXT: Color32 = Color32::from_rgb(242, 215, 165);
    pub const NOTICE_BG: Color32 = Color32::from_rgb(33, 28, 20);
    pub const NOTICE_BORDER: Color32 = Color32::from_rgb(74, 58, 31);

    pub const CONTROL_HOVER: Color32 = Color32::from_rgb(42, 46, 58);
    pub const CLOSE_HOVER: Color32 = Color32::from_rgb(232, 17, 35);
}

fn main() -> eframe::Result {
    let options = eframe::NativeOptions {
        viewport: ViewportBuilder::default()
            .with_title(APP_NAME)
            .with_inner_size([WINDOW_WIDTH, WINDOW_HEIGHT])
            .with_min_inner_size([WINDOW_WIDTH, WINDOW_HEIGHT])
            .with_resizable(false)
            .with_decorations(false)
            .with_icon(Arc::new(make_app_icon())),
        centered: true,
        ..Default::default()
    };

    eframe::run_native(
        APP_NAME,
        options,
        Box::new(|cc| Ok(Box::new(ZordyxApp::new(cc)))),
    )
}

struct ZordyxApp {
    windows: Vec<MinecraftWindow>,
    selected_hwnd: Option<isize>,
    /// Message shown after pressing Inject / Detach.
    inject_notice: Option<String>,
    /// True when the selected window's process has the overlay loaded.
    attached: bool,
    last_scan: Instant,
}

impl ZordyxApp {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        configure_fonts(&cc.egui_ctx);
        configure_style(&cc.egui_ctx);

        let mut app = Self {
            windows: Vec::new(),
            selected_hwnd: None,
            inject_notice: None,
            attached: false,
            last_scan: Instant::now(),
        };
        app.scan();
        app
    }

    /// Query Windows for open Minecraft windows. Called on startup, once per
    /// second, and whenever Refresh is clicked.
    fn scan(&mut self) {
        self.last_scan = Instant::now();
        let found = detect_minecraft_windows();

        if let Some(selected) = self.selected_hwnd {
            if !found.iter().any(|window| window.hwnd == selected) {
                self.selected_hwnd = None;
                self.inject_notice = None;
            }
        }
        self.windows = found;
        self.refresh_attached();
    }

    fn selected_window(&self) -> Option<&MinecraftWindow> {
        let selected = self.selected_hwnd?;
        self.windows.iter().find(|window| window.hwnd == selected)
    }

    /// Re-read the agent's attach marker for the selected window. Called on
    /// every scan, after Inject/Detach, and when the selection changes, so the
    /// button always reflects whether the overlay is currently loaded.
    fn refresh_attached(&mut self) {
        let attached = self
            .selected_window()
            .map(|window| injector::is_attached(window.pid))
            .unwrap_or(false);
        self.attached = attached;
    }

    fn select_window(&mut self, hwnd: isize) {
        if self.selected_hwnd != Some(hwnd) {
            self.selected_hwnd = Some(hwnd);
            self.inject_notice = None;
            self.refresh_attached();
        }
    }
}

impl eframe::App for ZordyxApp {
    fn update(&mut self, ctx: &Context, _frame: &mut eframe::Frame) {
        if self.last_scan.elapsed() >= SCAN_INTERVAL {
            self.scan();
        }

        TopBottomPanel::top("zordyx_title_bar")
            .exact_height(TITLEBAR_HEIGHT)
            .frame(Frame::NONE.fill(colors::TITLE_BG))
            .show(ctx, |ui| self.title_bar(ui, ctx));

        TopBottomPanel::bottom("zordyx_status_bar")
            .exact_height(FOOTER_HEIGHT)
            .frame(Frame::NONE.fill(colors::TITLE_BG))
            .show(ctx, |ui| self.status_bar(ui));

        CentralPanel::default()
            .frame(
                Frame::NONE
                    .fill(colors::BG)
                    .inner_margin(Margin::symmetric(24, 18)),
            )
            .show(ctx, |ui| self.body(ui, ctx));

        // Keep the clock-based auto scan ticking even when the pointer is idle.
        ctx.request_repaint_after(Duration::from_millis(250));
    }
}

// ---------------------------------------------------------------------------
// Title bar (custom minimize + close buttons)
// ---------------------------------------------------------------------------

#[derive(Clone, Copy)]
enum WindowControl {
    Minimize,
    Close,
}

impl ZordyxApp {
    fn title_bar(&mut self, ui: &mut Ui, ctx: &Context) {
        let bar = ui.max_rect();
        let painter = ui.painter().clone();

        // Drag handle: everything left of the two window buttons.
        let drag_rect = Rect::from_min_max(bar.min, pos2(bar.max.x - 92.0, bar.max.y));
        let drag = ui.interact(drag_rect, ui.id().with("titlebar_drag"), Sense::click_and_drag());
        if drag.drag_started() {
            ctx.send_viewport_cmd(ViewportCommand::StartDrag);
        }

        let close_rect = Rect::from_min_size(
            pos2(bar.max.x - 46.0, bar.min.y),
            vec2(46.0, bar.height()),
        );
        let minimize_rect = Rect::from_min_size(
            pos2(bar.max.x - 92.0, bar.min.y),
            vec2(46.0, bar.height()),
        );

        // Branding on the left.
        let left_rect = Rect::from_min_max(
            pos2(bar.min.x + 16.0, bar.min.y),
            pos2(bar.max.x - 104.0, bar.max.y),
        );
        let mut left = ui.new_child(
            UiBuilder::new()
                .max_rect(left_rect)
                .layout(Layout::left_to_right(Align::Center)),
        );
        left.spacing_mut().item_spacing.x = 9.0;

        let (logo_rect, _) = left.allocate_exact_size(vec2(26.0, 26.0), Sense::hover());
        paint_logo(&left.painter(), logo_rect);

        left.label(
            RichText::new("Zordyx")
                .font(font_bold(15.0))
                .color(colors::TEXT),
        );

        let (pill_rect, _) = left.allocate_exact_size(vec2(46.0, 18.0), Sense::hover());
        left.painter()
            .rect_filled(pill_rect, CornerRadius::same(5), colors::ACCENT_SOFT);
        left.painter().text(
            pill_rect.center(),
            Align2::CENTER_CENTER,
            "CLIENT",
            font_semibold(9.0),
            colors::ACCENT_LIGHT,
        );

        left.label(
            RichText::new("\u{2022}")
                .font(FontId::proportional(12.0))
                .color(colors::TEXT_DIM),
        );
        left.label(
            RichText::new("Minecraft 1.21.11 Fabric injector")
                .font(FontId::proportional(12.0))
                .color(colors::TEXT_DIM),
        );

        // Hairline separating the title bar from the content.
        painter.hline(
            bar.x_range(),
            bar.max.y - 0.5,
            Stroke::new(1.0, colors::BORDER_SUBTLE),
        );

        let minimize = window_control(ui, minimize_rect, WindowControl::Minimize);
        if minimize.clicked() {
            ctx.send_viewport_cmd(ViewportCommand::Minimized(true));
        }

        let close = window_control(ui, close_rect, WindowControl::Close);
        if close.clicked() {
            ctx.send_viewport_cmd(ViewportCommand::Close);
        }
    }

    fn status_bar(&mut self, ui: &mut Ui) {
        let bar = ui.max_rect();
        ui.painter().hline(
            bar.x_range(),
            bar.min.y + 0.5,
            Stroke::new(1.0, colors::BORDER_SUBTLE),
        );

        let inner = bar.shrink2(vec2(20.0, 0.0));
        let mut child = ui.new_child(
            UiBuilder::new()
                .max_rect(inner)
                .layout(Layout::left_to_right(Align::Center)),
        );
        child.spacing_mut().item_spacing.x = 7.0;

        let (dot_rect, _) = child.allocate_exact_size(vec2(8.0, 8.0), Sense::hover());
        child
            .painter()
            .circle_filled(dot_rect.center(), 3.2, colors::GREEN);
        child.label(
            RichText::new("Live detection active")
                .font(font_semibold(11.5))
                .color(colors::TEXT_MUTED),
        );
        child.label(
            RichText::new("\u{2022}")
                .font(FontId::proportional(11.0))
                .color(colors::TEXT_DIM),
        );
        child.label(
            RichText::new("Refreshes every second")
                .font(FontId::proportional(11.5))
                .color(colors::TEXT_DIM),
        );

        child.with_layout(Layout::right_to_left(Align::Center), |ui| {
            let status = if self.attached {
                "Overlay injected \u{2022} detach anytime"
            } else {
                "Placeholder overlay ready"
            };
            ui.label(
                RichText::new(status)
                    .font(font_semibold(11.5))
                    .color(colors::GREEN),
            );
        });
    }
}

fn window_control(ui: &mut Ui, rect: Rect, kind: WindowControl) -> Response {
    let id = match kind {
        WindowControl::Minimize => "window_minimize",
        WindowControl::Close => "window_close",
    };
    let response = ui.interact(rect, ui.id().with(id), Sense::click());
    let hovered = response.hovered();

    let hover_fill = match kind {
        WindowControl::Minimize if hovered => Some(colors::CONTROL_HOVER),
        WindowControl::Close if hovered => Some(colors::CLOSE_HOVER),
        _ => None,
    };
    if let Some(fill) = hover_fill {
        ui.painter()
            .rect_filled(rect, CornerRadius::same(0), fill);
    }

    let icon_color = if hovered {
        Color32::WHITE
    } else {
        colors::TEXT_MUTED
    };
    let center = rect.center();
    match kind {
        WindowControl::Minimize => {
            ui.painter().line_segment(
                [
                    pos2(center.x - 5.0, center.y + 0.5),
                    pos2(center.x + 5.0, center.y + 0.5),
                ],
                Stroke::new(1.4, icon_color),
            );
        }
        WindowControl::Close => {
            let d = 4.6;
            let stroke = Stroke::new(1.4, icon_color);
            ui.painter().line_segment(
                [
                    pos2(center.x - d, center.y - d),
                    pos2(center.x + d, center.y + d),
                ],
                stroke,
            );
            ui.painter().line_segment(
                [
                    pos2(center.x + d, center.y - d),
                    pos2(center.x - d, center.y + d),
                ],
                stroke,
            );
        }
    }

    if hovered {
        response.on_hover_cursor(CursorIcon::PointingHand)
    } else {
        response
    }
}

fn paint_logo(painter: &Painter, rect: Rect) {
    painter.rect_filled(rect, CornerRadius::same(8), colors::ACCENT);

    let c = rect.center();
    let z = vec![
        pos2(c.x - 5.2, c.y - 5.0),
        pos2(c.x + 5.2, c.y - 5.0),
        pos2(c.x - 5.2, c.y + 5.0),
        pos2(c.x + 5.2, c.y + 5.0),
    ];
    painter.add(Shape::line(z, Stroke::new(2.2, Color32::WHITE)));
}

// ---------------------------------------------------------------------------
// Main body
// ---------------------------------------------------------------------------

impl ZordyxApp {
    fn body(&mut self, ui: &mut Ui, ctx: &Context) {
        self.header(ui, ctx);
        ui.add_space(16.0);

        let available = ui.available_size();
        let panel_height = available.y.max(300.0);
        let list_width = (available.x - RIGHT_PANEL_WIDTH - 16.0).max(360.0);

        ui.horizontal_top(|ui| {
            ui.spacing_mut().item_spacing.x = 16.0;

            ui.allocate_ui_with_layout(
                vec2(list_width, panel_height),
                Layout::top_down(Align::Min),
                |ui| {
                    ui.set_min_width(list_width);
                    ui.set_min_height(panel_height);
                    self.list_panel(ui);
                },
            );

            ui.allocate_ui_with_layout(
                vec2(RIGHT_PANEL_WIDTH, panel_height),
                Layout::top_down(Align::Min),
                |ui| {
                    ui.set_min_width(RIGHT_PANEL_WIDTH);
                    ui.set_min_height(panel_height);
                    self.target_panel(ui);
                },
            );
        });
    }

    fn header(&mut self, ui: &mut Ui, ctx: &Context) {
        let count = self.windows.len();

        ui.horizontal(|ui| {
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 3.0;
                ui.label(
                    RichText::new("Minecraft Instances")
                        .font(font_bold(25.0))
                        .color(colors::TEXT),
                );
                ui.label(
                    RichText::new(
                        "Open Minecraft windows are detected automatically. Pick the game window you want to target.",
                    )
                    .font(FontId::proportional(13.0))
                    .color(colors::TEXT_MUTED),
                );
            });

            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let refresh = secondary_button(ui, "Refresh");
                if refresh.clicked() {
                    self.scan();
                }
                if refresh.hovered() {
                    ctx.set_cursor_icon(CursorIcon::PointingHand);
                }

                ui.add_space(8.0);
                open_count_badge(ui, count);
            });
        });
    }

    fn list_panel(&mut self, ui: &mut Ui) {
        let size = ui.available_size();
        let (rect, _) = ui.allocate_exact_size(size, Sense::hover());
        let painter = ui.painter().clone();
        painter.rect(
            rect,
            CornerRadius::same(14),
            colors::PANEL,
            Stroke::new(1.0, colors::BORDER),
            StrokeKind::Inside,
        );

        let inner = rect.shrink(12.0);
        let header_height = 30.0;

        let header_rect =
            Rect::from_min_size(inner.min, vec2(inner.width(), header_height));
        let mut header = ui.new_child(
            UiBuilder::new()
                .max_rect(header_rect)
                .layout(Layout::left_to_right(Align::Center)),
        );
        header.add_space(4.0);
        header.label(
            RichText::new("DETECTED WINDOWS")
                .font(font_semibold(10.5))
                .color(colors::TEXT_DIM),
        );
        let count = self.windows.len();
        header.with_layout(Layout::right_to_left(Align::Center), |ui| {
            let label = if count == 1 {
                "1 found".to_owned()
            } else {
                format!("{count} found")
            };
            ui.label(
                RichText::new(label)
                    .font(font_semibold(11.0))
                    .color(colors::TEXT_DIM),
            );
        });

        let list_rect = Rect::from_min_max(
            pos2(inner.min.x, inner.min.y + header_height),
            inner.max,
        );

        if self.windows.is_empty() {
            paint_empty_state(ui.painter(), list_rect);
            return;
        }

        let windows = self.windows.clone();
        let selected = self.selected_hwnd;
        let mut clicked_hwnd: Option<isize> = None;

        let mut list_ui = ui.new_child(
            UiBuilder::new()
                .max_rect(list_rect)
                .layout(Layout::top_down(Align::Min)),
        );
        ScrollArea::vertical()
            .id_salt("zordyx_minecraft_window_list")
            .auto_shrink([false, false])
            .show(&mut list_ui, |ui| {
                ui.spacing_mut().item_spacing.y = 8.0;
                for window in &windows {
                    let is_selected = selected == Some(window.hwnd);
                    let response = window_card(ui, window, is_selected);
                    if response.clicked() {
                        clicked_hwnd = Some(window.hwnd);
                    }
                }
                ui.add_space(2.0);
            });

        if let Some(hwnd) = clicked_hwnd {
            self.select_window(hwnd);
        }
    }

    fn target_panel(&mut self, ui: &mut Ui) {
        let size = ui.available_size();
        let (rect, _) = ui.allocate_exact_size(size, Sense::hover());
        let painter = ui.painter().clone();
        painter.rect(
            rect,
            CornerRadius::same(14),
            colors::PANEL,
            Stroke::new(1.0, colors::BORDER),
            StrokeKind::Inside,
        );

        let inner = rect.shrink(18.0);
        let mut panel = ui.new_child(
            UiBuilder::new()
                .max_rect(inner)
                .layout(Layout::top_down(Align::Min)),
        );

        panel.label(
            RichText::new("INJECTION TARGET")
                .font(font_semibold(10.5))
                .color(colors::TEXT_DIM),
        );
        panel.add_space(10.0);

        let selected = self.selected_window().cloned();

        if let Some(window) = selected {
            target_card(&mut panel, &window);
            panel.add_space(14.0);

            if self.attached {
                attached_banner(&mut panel, window.pid);
                panel.add_space(10.0);

                if action_button(&mut panel, true, ActionKind::Detach, "Detach", "") {
                    self.inject_notice = Some(match injector::detach_placeholder(&window) {
                        Ok(message) => message,
                        Err(error) => format!("Detach failed: {error}"),
                    });
                    self.refresh_attached();
                }
                panel.add_space(10.0);

                if let Some(notice) = &self.inject_notice {
                    notice_box(&mut panel, notice);
                } else {
                    panel.label(
                        RichText::new(
                            "Overlay is loaded. Press Right Alt in-game to open it, or click Detach (or the Detach button inside the overlay) to unload it without closing Minecraft.",
                        )
                        .font(FontId::proportional(12.0))
                        .color(colors::TEXT_DIM),
                    );
                }
            } else {
                if action_button(&mut panel, true, ActionKind::Inject, "Inject", "") {
                    self.inject_notice = Some(match injector::inject_placeholder(&window) {
                        Ok(message) => message,
                        Err(error) => format!("Injection failed: {error}"),
                    });
                    self.refresh_attached();
                }
                panel.add_space(10.0);

                if let Some(notice) = &self.inject_notice {
                    notice_box(&mut panel, notice);
                } else {
                    panel.label(
                        RichText::new(
                            "Inject loads the Placeholder overlay into Minecraft 1.21.11 running Fabric. Press Right Alt in-game to open it.",
                        )
                        .font(FontId::proportional(12.0))
                        .color(colors::TEXT_DIM),
                    );
                }
            }
        } else {
            target_placeholder(&mut panel);
            panel.add_space(14.0);
            let _ = action_button(
                &mut panel,
                false,
                ActionKind::Inject,
                "Inject",
                "Select a Minecraft window from the list first",
            );
            panel.add_space(10.0);
            panel.label(
                RichText::new(
                    "Select a Minecraft window from the list to enable the Inject button.",
                )
                .font(FontId::proportional(12.0))
                .color(colors::TEXT_DIM),
            );
        }

        // Pin the short explainer to the bottom of the panel.
        const FOOTER_BLOCK_HEIGHT: f32 = 118.0;
        let remaining = panel.available_height();
        if remaining > FOOTER_BLOCK_HEIGHT + 14.0 {
            panel.add_space(remaining - FOOTER_BLOCK_HEIGHT);
        }

        divider(&mut panel, 7.0);
        how_it_works(&mut panel);
    }
}

fn open_count_badge(ui: &mut Ui, count: usize) {
    let text = format!("{count} open");
    let galley = ui
        .painter()
        .layout_no_wrap(text, font_semibold(12.0), colors::TEXT);
    let size = vec2(galley.size().x + 32.0, 28.0);
    let (rect, _) = ui.allocate_exact_size(size, Sense::hover());

    let (fill, border, dot) = if count > 0 {
        (colors::ACCENT_SOFT, colors::ACCENT_BORDER, colors::GREEN)
    } else {
        (colors::PANEL, colors::BORDER, colors::TEXT_DIM)
    };

    let painter = ui.painter();
    painter.rect(
        rect,
        CornerRadius::same(14),
        fill,
        Stroke::new(1.0, border),
        StrokeKind::Inside,
    );
    painter.circle_filled(pos2(rect.left() + 13.0, rect.center().y), 3.0, dot);
    painter.galley(
        pos2(
            rect.left() + 22.0,
            rect.center().y - galley.size().y / 2.0,
        ),
        galley,
        colors::TEXT,
    );
}

fn secondary_button(ui: &mut Ui, text: &str) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(108.0, 36.0), Sense::click());
    let hovered = response.hovered();
    let pressed = response.is_pointer_button_down_on();

    let (fill, border) = if pressed {
        (colors::BUTTON_ACTIVE, colors::ACCENT_BORDER)
    } else if hovered {
        (colors::CARD_HOVER, colors::BORDER_LIGHT)
    } else {
        (colors::PANEL, colors::BORDER)
    };

    let painter = ui.painter();
    painter.rect(
        rect,
        CornerRadius::same(9),
        fill,
        Stroke::new(1.0, border),
        StrokeKind::Inside,
    );
    paint_refresh_icon(
        painter,
        pos2(rect.left() + 21.0, rect.center().y),
        colors::TEXT,
        6.0,
    );
    painter.text(
        pos2(rect.left() + 36.0, rect.center().y),
        Align2::LEFT_CENTER,
        text,
        font_semibold(13.0),
        colors::TEXT,
    );
    response
}

fn paint_refresh_icon(painter: &Painter, center: Pos2, color: Color32, radius: f32) {
    let start = -50.0_f32.to_radians();
    let sweep = 300.0_f32.to_radians();
    let steps = 22;
    let mut points = Vec::with_capacity(steps + 1);
    for i in 0..=steps {
        let angle = start + sweep * i as f32 / steps as f32;
        points.push(pos2(
            center.x + radius * angle.cos(),
            center.y + radius * angle.sin(),
        ));
    }

    // Arrowhead at the starting end of the arc, pointing along the stroke.
    let tip = points[0];
    let direction = (points[1] - points[0]).normalized();
    let normal = vec2(-direction.y, direction.x);
    let back = tip - direction * 3.6;
    let arrow = vec![tip + direction * 1.2, back + normal * 3.0, back - normal * 3.0];

    painter.add(Shape::line(points, Stroke::new(1.5, color)));
    painter.add(Shape::convex_polygon(arrow, color, Stroke::NONE));
}

fn paint_empty_state(painter: &Painter, rect: Rect) {
    let cx = rect.center().x;
    let cy = rect.center().y - 22.0;

    // Soft halo + window glyph.
    painter.circle_filled(pos2(cx, cy - 24.0), 34.0, colors::PANEL_LIGHT);
    painter.circle_stroke(
        pos2(cx, cy - 24.0),
        34.0,
        Stroke::new(1.0, colors::BORDER),
    );

    let glyph = Rect::from_center_size(pos2(cx, cy - 24.0), vec2(28.0, 22.0));
    painter.rect(
        glyph,
        CornerRadius::same(4),
        colors::CARD,
        Stroke::new(1.5, colors::TEXT_MUTED),
        StrokeKind::Inside,
    );
    painter.hline(
        glyph.x_range().shrink(0.5),
        glyph.min.y + 7.0,
        Stroke::new(1.2, colors::TEXT_MUTED),
    );
    for i in 0..3 {
        painter.circle_filled(
            pos2(glyph.min.x + 5.0 + i as f32 * 4.0, glyph.min.y + 3.5),
            1.0,
            colors::TEXT_DIM,
        );
    }

    painter.text(
        pos2(cx, cy + 30.0),
        Align2::CENTER_CENTER,
        "No Minecraft windows found",
        font_semibold(16.0),
        colors::TEXT,
    );
    painter.text(
        pos2(cx, cy + 54.0),
        Align2::CENTER_CENTER,
        "Launch Minecraft and keep it running.",
        FontId::proportional(13.0),
        colors::TEXT_MUTED,
    );
    painter.text(
        pos2(cx, cy + 73.0),
        Align2::CENTER_CENTER,
        "Java and Bedrock windows appear here automatically.",
        FontId::proportional(13.0),
        colors::TEXT_MUTED,
    );
}

// ---------------------------------------------------------------------------
// Window cards
// ---------------------------------------------------------------------------

fn window_card(ui: &mut Ui, window: &MinecraftWindow, selected: bool) -> Response {
    let width = ui.available_width();
    let (rect, response) = ui.allocate_exact_size(vec2(width, 86.0), Sense::click());
    let hovered = response.contains_pointer();
    let painter = ui.painter().clone();

    let (fill, stroke) = if selected {
        (
            colors::CARD_SELECTED,
            Stroke::new(1.4, colors::ACCENT),
        )
    } else if hovered {
        (
            colors::CARD_HOVER,
            Stroke::new(1.0, colors::BORDER_LIGHT),
        )
    } else {
        (
            colors::CARD,
            Stroke::new(1.0, colors::BORDER_SUBTLE),
        )
    };
    painter.rect(rect, CornerRadius::same(11), fill, stroke, StrokeKind::Inside);

    if selected {
        let bar = Rect::from_min_size(
            pos2(rect.left() + 1.0, rect.top() + 15.0),
            vec2(3.0, rect.height() - 30.0),
        );
        painter.rect_filled(bar, CornerRadius::same(2), colors::ACCENT);
    }

    // Game tile on the left.
    let icon_rect = Rect::from_min_size(
        pos2(rect.left() + 16.0, rect.center().y - 20.0),
        vec2(40.0, 40.0),
    );
    painter.rect(
        icon_rect,
        CornerRadius::same(10),
        if selected {
            colors::ACCENT_SOFT
        } else {
            colors::ICON_BG
        },
        Stroke::new(
            1.0,
            if selected {
                colors::ACCENT_BORDER
            } else {
                colors::BORDER
            },
        ),
        StrokeKind::Inside,
    );
    paint_cube_icon(
        &painter,
        icon_rect.center(),
        if selected {
            colors::ACCENT_LIGHT
        } else {
            colors::TEXT_MUTED
        },
    );

    // Text block.
    let text_rect = Rect::from_min_max(
        pos2(icon_rect.max.x + 14.0, rect.top() + 11.0),
        pos2(rect.max.x - 38.0, rect.max.y - 8.0),
    );
    let mut text_ui = ui.new_child(
        UiBuilder::new()
            .max_rect(text_rect)
            .layout(Layout::top_down(Align::Min)),
    );
    text_ui.spacing_mut().item_spacing.y = 2.5;

    text_ui.add(
        Label::new(
            RichText::new(window.heading())
                .font(font_semibold(16.0))
                .color(colors::TEXT),
        )
        .truncate(),
    );
    text_ui.add(
        Label::new(
            RichText::new(truncate_chars(&window.title, 58))
                .font(FontId::proportional(12.5))
                .color(colors::TEXT_MUTED),
        )
        .truncate(),
    );

    let meta = window.process_line();
    text_ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        edition_pill(ui, window.edition);
        ui.add(
            Label::new(
                RichText::new(meta)
                    .font(FontId::proportional(11.5))
                    .color(colors::TEXT_DIM),
            )
            .truncate(),
        );
    });

    // Selection indicator on the right.
    let indicator = pos2(rect.right() - 23.0, rect.center().y);
    if selected {
        painter.circle_filled(indicator, 9.0, colors::ACCENT);
        let check = Stroke::new(1.8, Color32::WHITE);
        painter.line_segment(
            [
                pos2(indicator.x - 4.0, indicator.y + 0.2),
                pos2(indicator.x - 1.2, indicator.y + 3.0),
            ],
            check,
        );
        painter.line_segment(
            [
                pos2(indicator.x - 1.2, indicator.y + 3.0),
                pos2(indicator.x + 4.3, indicator.y - 3.0),
            ],
            check,
        );
    } else {
        painter.circle_stroke(
            indicator,
            8.0,
            Stroke::new(
                1.4,
                if hovered {
                    colors::TEXT_MUTED
                } else {
                    colors::BORDER_LIGHT
                },
            ),
        );
    }

    if hovered {
        response.on_hover_cursor(CursorIcon::PointingHand)
    } else {
        response
    }
}

fn edition_pill(ui: &mut Ui, edition: Edition) {
    let (text, text_color, fill, border) = match edition {
        Edition::Java => (
            "JAVA",
            colors::ACCENT_LIGHT,
            colors::ACCENT_SOFT,
            colors::ACCENT_BORDER,
        ),
        Edition::Bedrock => (
            "BEDROCK",
            colors::GREEN,
            colors::GREEN_SOFT,
            colors::GREEN_BORDER,
        ),
        Edition::Unknown => (
            "UNKNOWN",
            colors::TEXT_MUTED,
            colors::PANEL_LIGHT,
            colors::BORDER,
        ),
    };

    let galley = ui
        .painter()
        .layout_no_wrap(text.to_owned(), font_semibold(9.0), text_color);
    let (rect, _) = ui.allocate_exact_size(vec2(galley.size().x + 14.0, 17.0), Sense::hover());
    let painter = ui.painter();
    painter.rect(
        rect,
        CornerRadius::same(4),
        fill,
        Stroke::new(1.0, border),
        StrokeKind::Inside,
    );
    painter.galley(
        pos2(
            rect.center().x - galley.size().x / 2.0,
            rect.center().y - galley.size().y / 2.0,
        ),
        galley,
        text_color,
    );
}

fn paint_cube_icon(painter: &Painter, center: Pos2, color: Color32) {
    let top = pos2(center.x, center.y - 9.5);
    let upper_left = pos2(center.x - 8.5, center.y - 4.5);
    let upper_right = pos2(center.x + 8.5, center.y - 4.5);
    let middle = pos2(center.x, center.y + 0.5);
    let lower_left = pos2(center.x - 8.5, center.y + 5.5);
    let lower_right = pos2(center.x + 8.5, center.y + 5.5);
    let bottom = pos2(center.x, center.y + 10.5);

    let stroke = Stroke::new(1.5, color);
    // Hexagon outline.
    painter.line_segment([top, upper_right], stroke);
    painter.line_segment([upper_right, lower_right], stroke);
    painter.line_segment([lower_right, bottom], stroke);
    painter.line_segment([bottom, lower_left], stroke);
    painter.line_segment([lower_left, upper_left], stroke);
    painter.line_segment([upper_left, top], stroke);
    // Inner "Y" to make it read as a cube.
    painter.line_segment([upper_left, middle], stroke);
    painter.line_segment([upper_right, middle], stroke);
    painter.line_segment([middle, bottom], stroke);
}

fn truncate_chars(value: &str, max_chars: usize) -> String {
    if value.chars().count() <= max_chars {
        return value.to_owned();
    }
    let mut shortened: String = value.chars().take(max_chars.saturating_sub(3)).collect();
    shortened.push_str("...");
    shortened
}

// ---------------------------------------------------------------------------
// Target panel widgets
// ---------------------------------------------------------------------------

fn target_card(ui: &mut Ui, window: &MinecraftWindow) {
    let width = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(width, 108.0), Sense::hover());
    let painter = ui.painter().clone();

    painter.rect(
        rect,
        CornerRadius::same(11),
        colors::CARD,
        Stroke::new(1.0, colors::ACCENT_BORDER),
        StrokeKind::Inside,
    );

    let icon_rect = Rect::from_min_size(pos2(rect.left() + 14.0, rect.top() + 14.0), vec2(38.0, 38.0));
    painter.rect(
        icon_rect,
        CornerRadius::same(9),
        colors::ACCENT_SOFT,
        Stroke::new(1.0, colors::ACCENT_BORDER),
        StrokeKind::Inside,
    );
    paint_cube_icon(&painter, icon_rect.center(), colors::ACCENT_LIGHT);

    let text_rect = Rect::from_min_max(
        pos2(icon_rect.max.x + 11.0, rect.top() + 11.0),
        pos2(rect.max.x - 12.0, rect.top() + 68.0),
    );
    let mut text_ui = ui.new_child(
        UiBuilder::new()
            .max_rect(text_rect)
            .layout(Layout::top_down(Align::Min)),
    );
    text_ui.spacing_mut().item_spacing.y = 1.5;

    text_ui.add(
        Label::new(
            RichText::new(window.heading())
                .font(font_semibold(16.5))
                .color(colors::TEXT),
        )
        .truncate(),
    );

    let edition_line = format!("{}  \u{2022}  PID {}", window.edition.label(), window.pid);
    text_ui.add(
        Label::new(
            RichText::new(edition_line)
                .font(FontId::proportional(11.5))
                .color(colors::TEXT_MUTED),
        )
        .truncate(),
    );
    text_ui.add(
        Label::new(
            RichText::new(window.process.as_deref().unwrap_or("process unavailable"))
                .font(FontId::proportional(11.0))
                .color(colors::TEXT_DIM),
        )
        .truncate(),
    );

    painter.hline(
        (rect.left() + 14.0)..=(rect.right() - 14.0),
        rect.top() + 72.0,
        Stroke::new(1.0, colors::BORDER_SUBTLE),
    );

    let title_rect = Rect::from_min_max(
        pos2(rect.left() + 14.0, rect.top() + 74.0),
        pos2(rect.max.x - 14.0, rect.bottom() - 5.0),
    );
    let mut title_ui = ui.new_child(
        UiBuilder::new()
            .max_rect(title_rect)
            .layout(Layout::left_to_right(Align::Center)),
    );
    title_ui.add(
        Label::new(
            RichText::new(window.title.clone())
                .font(FontId::proportional(11.5))
                .color(colors::TEXT_MUTED),
        )
        .truncate(),
    );
}

fn target_placeholder(ui: &mut Ui) {
    let width = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(width, 108.0), Sense::hover());
    let painter = ui.painter().clone();

    painter.rect(
        rect,
        CornerRadius::same(11),
        colors::CARD,
        Stroke::new(1.0, colors::BORDER),
        StrokeKind::Inside,
    );

    let icon_center = pos2(rect.left() + 36.0, rect.center().y);
    painter.circle_filled(icon_center, 20.0, colors::PANEL_LIGHT);
    paint_cube_icon(&painter, icon_center, colors::TEXT_DIM);

    let text_rect = Rect::from_min_max(
        pos2(rect.left() + 68.0, rect.center().y - 22.0),
        pos2(rect.max.x - 12.0, rect.center().y + 22.0),
    );
    let mut text_ui = ui.new_child(
        UiBuilder::new()
            .max_rect(text_rect)
            .layout(Layout::top_down(Align::Min)),
    );
    text_ui.spacing_mut().item_spacing.y = 2.0;
    text_ui.add(
        Label::new(
            RichText::new("No target selected")
                .font(font_semibold(14.5))
                .color(colors::TEXT_MUTED),
        )
        .truncate(),
    );
    text_ui.add(
        Label::new(
            RichText::new("Pick a window on the left")
                .font(FontId::proportional(11.5))
                .color(colors::TEXT_DIM),
        )
        .truncate(),
    );
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum ActionKind {
    Inject,
    Detach,
}

/// Green status card shown when the selected window already has the overlay.
fn attached_banner(ui: &mut Ui, pid: u32) {
    let width = ui.available_width();
    let height = 48.0;
    let (rect, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
    let painter = ui.painter();
    painter.rect(
        rect,
        CornerRadius::same(10),
        colors::GREEN_SOFT,
        Stroke::new(1.0, colors::GREEN_BORDER),
        StrokeKind::Inside,
    );
    painter.circle_filled(pos2(rect.left() + 18.0, rect.center().y), 4.0, colors::GREEN);
    painter.text(
        pos2(rect.left() + 32.0, rect.top() + 16.0),
        Align2::LEFT_CENTER,
        "Injected",
        font_semibold(13.0),
        colors::TEXT,
    );
    painter.text(
        pos2(rect.left() + 32.0, rect.top() + 33.0),
        Align2::LEFT_CENTER,
        format!("Placeholder overlay active \u{2022} PID {pid}"),
        FontId::proportional(11.0),
        colors::TEXT_MUTED,
    );
}

/// Returns true only when enabled and clicked.
fn action_button(ui: &mut Ui, enabled: bool, kind: ActionKind, label: &str, disabled_hint: &str) -> bool {
    let width = ui.available_width();
    let (rect, response) = ui.allocate_exact_size(vec2(width, 50.0), Sense::click());
    let hovered = enabled && response.hovered();
    let pressed = enabled && response.is_pointer_button_down_on();

    let detach = kind == ActionKind::Detach;
    let detach_base = Color32::from_rgb(146, 46, 58);
    let detach_hover = Color32::from_rgb(176, 58, 72);
    let detach_pressed = Color32::from_rgb(116, 36, 46);

    let fill = if !enabled {
        colors::DISABLED_BG
    } else if detach {
        if pressed {
            detach_pressed
        } else if hovered {
            detach_hover
        } else {
            detach_base
        }
    } else if pressed {
        colors::ACCENT_PRESSED
    } else if hovered {
        colors::ACCENT_HOVER
    } else {
        colors::ACCENT
    };
    let text_color = if enabled {
        Color32::WHITE
    } else {
        colors::TEXT_DIM
    };
    let border = if !enabled {
        colors::BORDER_SUBTLE
    } else if detach {
        if hovered {
            Color32::from_rgb(254, 178, 188)
        } else {
            Color32::from_rgb(206, 92, 106)
        }
    } else if hovered {
        colors::ACCENT_LIGHT
    } else {
        colors::ACCENT_HOVER
    };

    let painter = ui.painter();
    painter.rect(
        rect,
        CornerRadius::same(11),
        fill,
        Stroke::new(1.0, border),
        StrokeKind::Inside,
    );

    let galley = painter.layout_no_wrap(label.to_owned(), font_bold(15.5), text_color);
    let group_width = 16.0 + 8.0 + galley.size().x;
    let group_left = rect.center().x - group_width / 2.0;

    if detach {
        paint_eject_icon(
            painter,
            pos2(group_left + 8.0, rect.center().y),
            6.5,
            text_color,
        );
    } else {
        paint_bolt(
            painter,
            pos2(group_left + 7.0, rect.center().y),
            7.5,
            text_color,
        );
    }
    painter.galley(
        pos2(
            group_left + 24.0,
            rect.center().y - galley.size().y / 2.0,
        ),
        galley,
        text_color,
    );

    let clicked = enabled && response.clicked();
    if enabled && hovered {
        let _ = response.on_hover_cursor(CursorIcon::PointingHand);
    } else if !enabled {
        let _ = response.on_hover_text(disabled_hint);
    }
    clicked
}

fn paint_eject_icon(painter: &Painter, center: Pos2, size: f32, color: Color32) {
    let triangle = vec![
        pos2(center.x, center.y - size),
        pos2(center.x - size * 0.95, center.y + size * 0.22),
        pos2(center.x + size * 0.95, center.y + size * 0.22),
    ];
    painter.add(Shape::convex_polygon(triangle, color, Stroke::NONE));
    painter.line_segment(
        [
            pos2(center.x - size * 0.95, center.y + size * 0.8),
            pos2(center.x + size * 0.95, center.y + size * 0.8),
        ],
        Stroke::new(2.0, color),
    );
}

fn paint_bolt(painter: &Painter, center: Pos2, size: f32, color: Color32) {
    let points = vec![
        pos2(center.x + size * 0.38, center.y - size),
        pos2(center.x - size * 0.56, center.y + size * 0.12),
        pos2(center.x + size * 0.04, center.y + size * 0.12),
        pos2(center.x - size * 0.34, center.y + size),
    ];
    painter.add(Shape::line(points, Stroke::new(1.8, color)));
}

fn notice_box(ui: &mut Ui, message: &str) {
    let width = ui.available_width();
    let text_width = (width - 48.0).max(60.0);
    let galley = ui.painter().layout(
        message.to_owned(),
        FontId::proportional(12.0),
        colors::AMBER_TEXT,
        text_width,
    );
    let height = (galley.size().y + 22.0).max(46.0);
    let (rect, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
    let painter = ui.painter();

    painter.rect(
        rect,
        CornerRadius::same(10),
        colors::NOTICE_BG,
        Stroke::new(1.0, colors::NOTICE_BORDER),
        StrokeKind::Inside,
    );
    painter.circle_filled(
        pos2(rect.left() + 17.0, rect.top() + 17.0),
        3.6,
        colors::AMBER,
    );
    painter.galley(
        pos2(
            rect.left() + 30.0,
            rect.center().y - galley.size().y / 2.0,
        ),
        galley,
        colors::AMBER_TEXT,
    );
}

fn divider(ui: &mut Ui, gap: f32) {
    ui.add_space(gap);
    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 1.0), Sense::hover());
    ui.painter().hline(
        rect.x_range(),
        rect.center().y,
        Stroke::new(1.0, colors::BORDER_SUBTLE),
    );
    ui.add_space(gap);
}

fn how_it_works(ui: &mut Ui) {
    ui.label(
        RichText::new("HOW IT WORKS")
            .font(font_semibold(10.5))
            .color(colors::TEXT_DIM),
    );
    ui.add_space(8.0);

    let steps = [
        ("1", "Launch Minecraft 1.21.11 with Fabric"),
        ("2", "Inject, then press Right Alt in-game"),
        ("3", "Detach anytime without closing the game"),
    ];

    for (number, text) in steps {
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 9.0;
            let (badge, _) = ui.allocate_exact_size(vec2(18.0, 18.0), Sense::hover());
            ui.painter()
                .circle_filled(badge.center(), 9.0, colors::PANEL_LIGHT);
            ui.painter().text(
                badge.center(),
                Align2::CENTER_CENTER,
                number,
                font_semibold(10.0),
                colors::TEXT_MUTED,
            );
            ui.label(
                RichText::new(text)
                    .font(FontId::proportional(12.0))
                    .color(colors::TEXT_MUTED),
            );
        });
        ui.add_space(6.0);
    }
}

// ---------------------------------------------------------------------------
// Fonts, style, and runtime window icon
// ---------------------------------------------------------------------------

fn font_bold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("bold".into()))
}

fn font_semibold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("semibold".into()))
}

fn configure_fonts(ctx: &Context) {
    let mut fonts = FontDefinitions::default();

    // Regular Segoe UI first, keeping egui's fallback fonts behind it.
    let proportional_fallback = fonts
        .families
        .get(&FontFamily::Proportional)
        .cloned()
        .unwrap_or_default();
    let monospace_fallback = fonts
        .families
        .get(&FontFamily::Monospace)
        .cloned()
        .unwrap_or_default();

    let mut regular = proportional_fallback;
    if let Ok(bytes) = std::fs::read(r"C:\Windows\Fonts\segoeui.ttf") {
        fonts.font_data.insert(
            "zordyx_regular".to_owned(),
            Arc::new(FontData::from_owned(bytes)),
        );
        regular.insert(0, "zordyx_regular".to_owned());
    }
    fonts.families.insert(FontFamily::Proportional, regular);

    // Named "semibold" family (Segoe UI Semibold, then regular + fallbacks).
    let mut semibold = fonts
        .families
        .get(&FontFamily::Proportional)
        .cloned()
        .unwrap_or_default();
    if let Ok(bytes) = std::fs::read(r"C:\Windows\Fonts\seguisb.ttf") {
        fonts.font_data.insert(
            "zordyx_semibold".to_owned(),
            Arc::new(FontData::from_owned(bytes)),
        );
        semibold.insert(0, "zordyx_semibold".to_owned());
    }
    fonts
        .families
        .insert(FontFamily::Name("semibold".into()), semibold);

    // Named "bold" family (Segoe UI Bold, then regular + fallbacks).
    let mut bold = fonts
        .families
        .get(&FontFamily::Proportional)
        .cloned()
        .unwrap_or_default();
    if let Ok(bytes) = std::fs::read(r"C:\Windows\Fonts\segoeuib.ttf") {
        fonts.font_data.insert(
            "zordyx_bold".to_owned(),
            Arc::new(FontData::from_owned(bytes)),
        );
        bold.insert(0, "zordyx_bold".to_owned());
    }
    fonts.families.insert(FontFamily::Name("bold".into()), bold);

    // Monospace family for anything numeric (kept for future diagnostics).
    let mut mono = monospace_fallback;
    if let Ok(bytes) = std::fs::read(r"C:\Windows\Fonts\consola.ttf") {
        fonts.font_data.insert(
            "zordyx_mono".to_owned(),
            Arc::new(FontData::from_owned(bytes)),
        );
        mono.insert(0, "zordyx_mono".to_owned());
    }
    fonts.families.insert(FontFamily::Monospace, mono);

    ctx.set_fonts(fonts);
}

fn configure_style(ctx: &Context) {
    let mut style = (*ctx.style()).clone();
    style.visuals = egui::Visuals::dark();
    style.visuals.override_text_color = Some(colors::TEXT);
    style.visuals.panel_fill = colors::BG;
    style.visuals.window_fill = colors::BG;
    style.visuals.extreme_bg_color = colors::TITLE_BG;
    style.visuals.faint_bg_color = colors::PANEL;
    style.visuals.selection.bg_fill = colors::ACCENT_SOFT;
    style.visuals.selection.stroke = Stroke::new(1.0, colors::ACCENT_LIGHT);
    style.visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, colors::BORDER_SUBTLE);
    style.spacing.item_spacing = vec2(8.0, 8.0);
    style
        .text_styles
        .insert(egui::TextStyle::Body, FontId::proportional(13.5));
    style
        .text_styles
        .insert(egui::TextStyle::Button, FontId::proportional(13.5));
    style
        .text_styles
        .insert(egui::TextStyle::Small, FontId::proportional(11.5));
    ctx.set_style(style);
}

/// Build the window/taskbar icon at runtime: a rounded violet tile with a white Z.
fn make_app_icon() -> egui::IconData {
    const SIZE: usize = 64;
    let mut rgba = vec![0u8; SIZE * SIZE * 4];
    let s = SIZE as f32;

    for y in 0..SIZE {
        for x in 0..SIZE {
            let px = x as f32 + 0.5;
            let py = y as f32 + 0.5;
            if !inside_rounded_rect(px, py, 0.0, 0.0, s, s, 14.0) {
                continue;
            }

            // Vertical violet gradient.
            let t = py / s;
            let mut pixel = [
                lerp_u8(140.0, 94.0, t),
                lerp_u8(110.0, 62.0, t),
                lerp_u8(255.0, 232.0, t),
                255,
            ];

            // Stylised Z.
            let in_z = (py >= 18.0 && py <= 24.0 && px >= 17.0 && px <= 47.0)
                || (py >= 40.0 && py <= 46.0 && px >= 17.0 && px <= 47.0)
                || (py > 24.0 && py < 40.0 && {
                    let progress = (py - 24.0) / 16.0;
                    let center = 47.0 + (17.0 - 47.0) * progress;
                    (px - center).abs() <= 3.6
                });
            if in_z {
                pixel = [255, 255, 255, 255];
            }

            let index = (y * SIZE + x) * 4;
            rgba[index..index + 4].copy_from_slice(&pixel);
        }
    }

    egui::IconData {
        rgba,
        width: SIZE as u32,
        height: SIZE as u32,
    }
}

fn inside_rounded_rect(px: f32, py: f32, x0: f32, y0: f32, x1: f32, y1: f32, radius: f32) -> bool {
    let cx = px.clamp(x0 + radius, x1 - radius);
    let cy = py.clamp(y0 + radius, y1 - radius);
    let dx = px - cx;
    let dy = py - cy;
    dx * dx + dy * dy <= radius * radius
}

fn lerp_u8(a: f32, b: f32, t: f32) -> u8 {
    (a + (b - a) * t).round().clamp(0.0, 255.0) as u8
}
