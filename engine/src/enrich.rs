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
}
