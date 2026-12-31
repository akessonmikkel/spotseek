//! Release data for YouTube downloads: cover, album, genre and date from iTunes, else Deezer.

use std::path::Path;
use std::time::Duration;

use anyhow::{Result, anyhow};
use id3::{TagLike, frame};
use serde_json::Value;

#[derive(Debug, Default, PartialEq)]
struct Info {
    artist: String,
    title: String,
    album: String,
    genre: String,
    date: String,
    track: u32,
    cover: String,
}

/// A title or name without punctuation and the parts that do not change the recording.
fn norm(s: &str) -> String {
    let re = regex::Regex::new(r"(?i)[\(\[](original( mix)?|feat[^\)\]]*|ft\.[^\)\]]*)[\)\]]| - original( mix)?$| (feat|ft)\.? .*$").unwrap();
    let s = re.replace_all(s, "").to_lowercase();
    s.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).collect::<Vec<_>>().join(" ")
}

/// Title, first artist and length must all agree: a wrong tag is worse than a missing one.
fn same(artist: &str, title: &str, secs: u32, got_artist: &str, got_title: &str, got_secs: u64) -> bool {
    let first = norm(artist.split(',').next().unwrap_or(""));
    !first.is_empty()
        && norm(title) == norm(got_title)
        && (secs == 0 || got_secs == 0 || u64::from(secs).abs_diff(got_secs) <= 10)
        && format!(" {} ", norm(got_artist)).contains(&format!(" {first} "))
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

fn from_itunes(v: &Value, artist: &str, title: &str, secs: u32) -> Option<Info> {
    let r = v["results"].as_array()?.iter().find(|r| {
        same(artist, title, secs, &text(&r["artistName"]), &text(&r["trackName"]), r["trackTimeMillis"].as_u64().unwrap_or(0) / 1000)
    })?;
    Some(Info {
        artist: text(&r["artistName"]),
        title: text(&r["trackName"]),
        album: text(&r["collectionName"]),
        genre: text(&r["primaryGenreName"]),
        date: text(&r["releaseDate"]).chars().take(10).collect(),
        track: r["trackNumber"].as_u64().unwrap_or(0) as u32,
        cover: text(&r["artworkUrl100"]).replace("100x100", "600x600"),
    })
}

async fn lookup(http: &reqwest::Client, artist: &str, title: &str, secs: u32) -> Result<Info> {
    let term = format!("{} {}", artist.split(',').next().unwrap_or(""), norm(title));
    let get = |url: reqwest::Url| async move { Ok::<Value, anyhow::Error>(serde_json::from_slice(&http.get(url).send().await?.error_for_status()?.bytes().await?)?) };

    let url = reqwest::Url::parse_with_params("https://itunes.apple.com/search", [("entity", "song"), ("limit", "15"), ("term", term.as_str())])?;
    if let Ok(v) = get(url).await {
        if let Some(info) = from_itunes(&v, artist, title, secs) {
            return Ok(info);
        }
    }

    let url = reqwest::Url::parse_with_params("https://api.deezer.com/search", [("limit", "15"), ("q", term.as_str())])?;
    let v = get(url).await?;
    let r = v["data"]
        .as_array()
        .and_then(|a| a.iter().find(|r| same(artist, title, secs, &text(&r["artist"]["name"]), &text(&r["title"]), r["duration"].as_u64().unwrap_or(0))))
        .ok_or_else(|| anyhow!("no matching release"))?;
    let mut info = Info {
        artist: text(&r["artist"]["name"]),
        title: text(&r["title"]),
        album: text(&r["album"]["title"]),
        cover: text(&r["album"]["cover_xl"]),
        ..Info::default()
    };
    if let Ok(al) = get(reqwest::Url::parse(&format!("https://api.deezer.com/album/{}", r["album"]["id"]))?).await {
        info.date = text(&al["release_date"]);
        info.genre = text(&al["genres"]["data"][0]["name"]);
    }
    Ok(info)
}

fn write(path: &Path, info: &Info, cover: Option<Vec<u8>>) -> Result<()> {
    let mut tag = id3::Tag::read_from_path(path).unwrap_or_default();
    if !info.artist.is_empty() {
        tag.set_artist(&info.artist);
    }
    if !info.title.is_empty() {
        tag.set_title(&info.title);
    }
    if !info.album.is_empty() {
        tag.set_album(&info.album);
    }
    if !info.genre.is_empty() {
        tag.set_genre(&info.genre);
    }
    if let Some(year) = info.date.get(..4).and_then(|y| y.parse().ok()) {
        // TYER, the year frame of ID3v2.3.
        tag.set_year(year);
    }
    if info.track > 0 {
        tag.set_track(info.track);
    }
    if let Some(data) = cover {
        tag.remove_all_pictures();
        tag.add_frame(frame::Picture {
            mime_type: if data.starts_with(b"\x89PNG") { "image/png" } else { "image/jpeg" }.into(),
            picture_type: frame::PictureType::CoverFront,
            description: String::new(),
            data,
        });
    }
    tag.write_to_path(path, id3::Version::Id3v23)?;
    Ok(())
}

/// Looks the track up and tags the mp3 at `path`.
pub async fn enrich(path: &Path, artist: &str, title: &str, secs: u32) -> Result<()> {
    let http = reqwest::Client::builder().timeout(Duration::from_secs(15)).build()?;
    let info = lookup(&http, artist, title, secs).await?;
    let mut cover = None;
    if !info.cover.is_empty() {
        if let Ok(r) = http.get(&info.cover).send().await.and_then(|r| r.error_for_status()) {
            cover = r.bytes().await.ok().map(|b| b.to_vec());
        }
    }
    let path = path.to_path_buf();
    tokio::task::spawn_blocking(move || write(&path, &info, cover)).await?
}

/// The genre written in a FLAC file's comment block.
fn flac_genre(path: &Path) -> Option<String> {
    use std::io::{Read, Seek, SeekFrom};
    let mut f = std::fs::File::open(path).ok()?;
    let mut head = [0u8; 4];
    f.read_exact(&mut head).ok()?;
    if &head != b"fLaC" {
        return None;
    }
    loop {
        f.read_exact(&mut head).ok()?;
        let len = u32::from_be_bytes([0, head[1], head[2], head[3]]) as usize;
        if head[0] & 0x7f == 4 {
            let mut block = vec![0; len];
            f.read_exact(&mut block).ok()?;
            return vorbis_genre(&block);
        }
        if head[0] & 0x80 != 0 {
            return None;
        }
        f.seek(SeekFrom::Current(len as i64)).ok()?;
    }
}

fn vorbis_genre(block: &[u8]) -> Option<String> {
    let mut at = 0usize;
    let mut next = |at: &mut usize| {
        let n = u32::from_le_bytes(block.get(*at..*at + 4)?.try_into().ok()?) as usize;
        *at += 4;
        Some(n)
    };
    let vendor = next(&mut at)?;
    at = at.checked_add(vendor)?;
    for _ in 0..next(&mut at)? {
        let n = next(&mut at)?;
        let entry = String::from_utf8_lossy(block.get(at..at.checked_add(n)?)?).into_owned();
        at += n;
        if let Some((key, value)) = entry.split_once('=') {
            if key.eq_ignore_ascii_case("genre") {
                return Some(value.to_string());
            }
        }
    }
    None
}

/// The genre folder of a song: from the file's own tags, else from iTunes or Deezer.
pub async fn genre(path: &Path, artist: &str, title: &str, secs: u32) -> String {
    let own = id3::Tag::read_from_path(path)
        .ok()
        .and_then(|t| t.genre_parsed().map(|g| g.into_owned()))
        .or_else(|| flac_genre(path));
    let found = match own.filter(|g| !g.trim().is_empty()) {
        Some(g) => Some(g),
        None => match reqwest::Client::builder().timeout(Duration::from_secs(15)).build() {
            Ok(http) => lookup(&http, artist, title, secs).await.ok().map(|i| i.genre),
            Err(_) => None,
        },
    };
    let name = crate::convert::safe_name(found.as_deref().unwrap_or(""));
    if name.is_empty() { "Unknown genre".into() } else { name }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_and_writes() {
        let v = serde_json::json!({"results":[{"artistName":"Byron Yeates","trackName":"Hyper Hyper","collectionName":"Time Machine",
            "primaryGenreName":"House","releaseDate":"2024-05-02T00:00:00Z","trackTimeMillis":368000,"trackNumber":2}]});
        let info = from_itunes(&v, "Byron Yeates", "Hyper Hyper (Original Mix)", 368).unwrap();
        assert!(from_itunes(&v, "Byron Yeates", "Hyper Hyper (Remix)", 368).is_none());
        assert!(from_itunes(&v, "Someone Else", "Hyper Hyper", 368).is_none());
        let path = std::env::temp_dir().join(format!("spotseek-enrich-{}.mp3", std::process::id()));
        std::fs::write(&path, [0u8; 64]).unwrap();
        write(&path, &info, Some(vec![0xff, 0xd8, 0xff])).unwrap();
        let tag = id3::Tag::read_from_path(&path).unwrap();
        std::fs::remove_file(&path).unwrap();
        assert_eq!((tag.album(), tag.genre(), tag.year()), (Some("Time Machine"), Some("House"), Some(2024)));
        assert_eq!(tag.pictures().count(), 1);
    }

    #[test]
    fn genre_from_flac_and_moving_into_its_folder() {
        let mut block = 0u32.to_le_bytes().to_vec();
        block.extend(1u32.to_le_bytes());
        block.extend(12u32.to_le_bytes());
        block.extend(b"GENRE=Trance");
        let dir = std::env::temp_dir().join(format!("spotseek-genre-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("A - B.flac");
        let mut data = b"fLaC".to_vec();
        data.extend([0x84, 0, 0, block.len() as u8]);
        data.extend(&block);
        std::fs::write(&file, data).unwrap();
        assert_eq!(flac_genre(&file).as_deref(), Some("Trance"));
        let moved = crate::convert::move_into(&dir.join("Trance"), &file).unwrap();
        assert_eq!(moved, dir.join("Trance").join("A - B.flac"));
        assert!(moved.is_file() && !file.exists());
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
