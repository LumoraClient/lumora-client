// No console window in release builds on Windows.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    lumora_launcher_lib::prepare_window_system();
    lumora_launcher_lib::run()
}
