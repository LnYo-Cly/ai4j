// Prevents additional console window on Windows in release, DO NOT REMOVE!!
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    if let Some(exit_code) = ai4j_studio_lib::maybe_run_internal_apply_update() {
        std::process::exit(exit_code);
    }
    ai4j_studio_lib::run();
}
