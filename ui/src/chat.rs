//! Private Soulseek messages. The engine runs as `spotseek-backend --cli --chat` while the chat
//! is open. Soulseek allows one connection per account, so a download closes the chat.

use std::io::{BufRead, BufReader, Write};
use std::process::{Child, ChildStdin, Command, Stdio};

use rune::TextEdit;

pub struct Line {
    pub who: String,
    pub mine: bool,
    pub text: String,
}

#[derive(Default)]
pub struct Chat {
    pub open: bool,
    pub ready: bool,
    pub status: String,
    pub lines: Vec<Line>,
    pub to: TextEdit,
    pub text: TextEdit,
    pub session: u64,
    child: Option<Child>,
    stdin: Option<ChildStdin>,
}

impl Chat {
    /// Starts the engine in chat mode. `on_line` gets each JSON line it writes.
    pub fn connect(&mut self, user: &str, pass: &str, on_line: impl Fn(u64, serde_json::Value) + Send + 'static) {
        self.close();
        self.open = true;
        self.session += 1;
        let session = self.session;
        let mut cmd = Command::new(crate::backend::binary());
        cmd.arg("--cli").arg("--chat");
        if !pass.is_empty() {
            cmd.arg("--user").arg(user).arg("--pass-stdin");
        }
        cmd.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            cmd.creation_flags(0x0800_0000); // no console window
        }
        let mut child = match cmd.spawn() {
            Ok(c) => c,
            Err(e) => {
                self.status = e.to_string();
                return;
            }
        };
        self.stdin = child.stdin.take();
        if let (false, Some(s)) = (pass.is_empty(), self.stdin.as_mut()) {
            let _ = writeln!(s, "{pass}");
        }
        if let Some(out) = child.stdout.take() {
            std::thread::spawn(move || {
                for line in BufReader::new(out).lines().map_while(Result::ok) {
                    if let Ok(v) = serde_json::from_str(&line) {
                        on_line(session, v);
                    }
                }
            });
        }
        self.child = Some(child);
    }

    pub fn event(&mut self, v: &serde_json::Value) {
        let field = |k: &str| v[k].as_str().unwrap_or("").to_string();
        match v["ev"].as_str() {
            Some("ready") => {
                self.ready = true;
                self.status.clear();
            }
            Some("msg") => self.lines.push(Line { who: field("from"), mine: false, text: field("text") }),
            Some("sent") => self.lines.push(Line { who: field("to"), mine: true, text: field("text") }),
            Some("error") => {
                self.ready = false;
                self.status = field("text");
            }
            _ => {}
        }
    }

    pub fn send(&mut self) {
        let (to, text) = (self.to.text.trim().to_string(), self.text.text.trim().to_string());
        if to.is_empty() || text.is_empty() || !self.ready {
            return;
        }
        if let Some(s) = self.stdin.as_mut() {
            let _ = writeln!(s, "{}", serde_json::json!({ "to": to, "text": text }));
            self.text.replace_text(String::new());
        }
    }

    pub fn close(&mut self) {
        self.open = false;
        self.ready = false;
        self.status.clear();
        self.stdin.take();
        if let Some(mut c) = self.child.take() {
            let _ = c.kill();
            let _ = c.wait();
        }
    }
}
