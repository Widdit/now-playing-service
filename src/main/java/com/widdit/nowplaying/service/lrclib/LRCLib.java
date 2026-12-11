package com.widdit.nowplaying.service.lrclib;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.widdit.nowplaying.entity.Lyric;
import com.widdit.nowplaying.entity.Track;
import com.widdit.nowplaying.util.SongMatchingUtil;
import com.widdit.nowplaying.util.SongUtil;
import com.widdit.nowplaying.util.TimeUtil;
import com.widdit.nowplaying.util.lyric.generator.LrcGenerator;
import com.widdit.nowplaying.util.lyric.generator.LysGenerator;
import com.widdit.nowplaying.util.lyric.model.LyricLine;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.util.List;
import java.util.Objects;

@Service
@Slf4j
public class LRCLib {

    // 缓存相关变量
    private String prevKeyword;
    private Track prevTrack;

    // 锁对象
    private final Object cacheLock = new Object();
    // API Url
    private static String url = "https://lrclib.net";

    /**
     * 根据关键词搜索歌曲，返回歌曲信息对象
     *
     * @param keyword 关键词
     * @return Track 歌曲元数据
     */
    public Track search(String keyword) throws Exception {
        log.info("从 LRCLib 获取歌曲信息..");

        String[] info = SongUtil.parseWindowTitle(keyword);
        String title = info[0];
        String artist = info[1];

        // 尝试从缓存获取 (加锁读取，保证读取到的是完整的一组数据)
        synchronized (cacheLock) {
            if (Objects.equals(keyword, prevKeyword) && prevTrack != null) {
                log.info("命中歌曲缓存：" + keyword);
                return prevTrack;
            }
        }

        String searchUrl = url + "/api/v2/search?" + "track_name=" + title + "&artist_name=" + artist;
        String respStr = sendGetRequest(searchUrl);
        JSONArray respArray = JSONArray.parseArray(respStr);

        if (respArray.isEmpty() || respArray == null) {
            throw new RuntimeException("LRCLib 搜索结果为空");
        }

        int maxCount = Math.min(respArray.size(), 10);
        JSONObject bestMatchSong = null;
        int highestSimilarity = -1;

        for (int i = 0; i < respArray.size(); i++) {
            JSONObject obj = respArray.getJSONObject(i);
            String trackName = obj.getString("trackName");
            String artistName = obj.getString("artistName");

            int similarity = SongMatchingUtil.calculateSimilarity(title, artist, trackName, artistName);

            if (similarity >= 100) {
                bestMatchSong = obj;
                break;
            }

            if (similarity > highestSimilarity) {
                highestSimilarity = similarity;
                bestMatchSong = obj;
            }
        }

        String id = bestMatchSong.getString("id");
        Integer duration = bestMatchSong.getInteger("duration");
        String album = bestMatchSong.getString("albumName");
        title = bestMatchSong.getString("trackName");
        artist = bestMatchSong.getString("artistName");

        String durationHuman = TimeUtil.getFormattedDuration(duration);


        Track track = Track.builder()
                .author(artist)
                .title(title)
                .album(album)
                .cover("https://i1.sndcdn.com/artworks-x8zI2HVC2pnkK7F5-4xKLyA-t1080x1080.jpg")
                .duration(duration)
                .durationHuman(durationHuman)
                .url("https://music.youtube.com/watch?v=dQw4w9WgXcQ")
                .id(id)
                .isVideo(false)
                .isAdvertisement(false)
                .inLibrary(false)
                .build();

        log.info("获取成功");

        // 更新缓存 (加锁写入)
        synchronized (cacheLock) {
            this.prevKeyword = keyword;
            this.prevTrack = track;
        }

        return track;

    }

    /**
     * 从 LRCLib 音乐获取歌词
     * @param keyword 关键词
     * @return
     * @throws Exception
     */
    public Lyric getLyric(String keyword) throws Exception {
        String[] parseResult = SongUtil.parseWindowTitle(keyword);
        String realTitle = parseResult[0];
        String realAuthor = parseResult[1];

        Track track = search(keyword);
        String id = track.getId();
        String title = track.getTitle();
        String author = track.getAuthor();
        Integer duration = track.getDuration();

        log.info("从 LRCLib 获取歌词中..");
        Lyric lyric = new Lyric();
        lyric.setSource("lrclib");
        lyric.setTitle(title);
        lyric.setAuthor(author);
        lyric.setDuration(duration);

        int similarity = SongMatchingUtil.calculateSimilarity(realTitle, realAuthor, title, author);

        int matchThreshold = SongMatchingUtil.EXACT_MATCH_THRESHOLD;
        // 对于歌手名缺失的情况，可适当降低阈值标准
        if (realAuthor == null || realAuthor.isBlank()) {
            matchThreshold = 75;
        }
        if (similarity < matchThreshold) {
            // 设置真实歌曲标题，而非错误歌曲标题
            lyric.setTitle(realTitle);
            lyric.setAuthor(realAuthor);

            // 宁可返回空歌词，也不要返回不匹配的歌词
            log.warn("LRCLib 歌词获取失败（未找到匹配歌曲）");
            return lyric;
        }

        String lyricUrl = url + "/api/get/" + id;
        String respStr = sendGetRequest(lyricUrl);
        JSONObject obj = JSONObject.parseObject(respStr);

        Boolean isInstrumental = obj.getBoolean("instrumental");

        if (Objects.equals(isInstrumental, true)) {
            log.info("LRCLib 搜索结果显示此歌曲无歌词");
            return lyric;
        }

        // 先检查 API 结果是否包含 YAML 文件
        String lyricFile = obj.getString("lyricsfile");
        if (lyricFile == null || lyricFile.isBlank()) {
            lyricFile = obj.getString("syncedLyrics");
        }
        // 若不包含尝试获取逐行歌词，若还是没有直接弃用
        if (lyricFile == null || lyricFile.isBlank()) {
            log.error("LRCLib 逐字和逐行歌词为空，弃用");
            return lyric;
        }

        LRCLibUtil lrcUtil = new LRCLibUtil();
        List<LyricLine> lrcLine = lrcUtil.parseLrc(lyricFile);
        String lrc = LrcGenerator.generate(lrcLine);
        String karaokeLrc = LysGenerator.generate(lrcLine);

        lyric.setHasLyric(true);
        lyric.setLrc(lrc);

        // 由于 lyric file 那边做了统一处理，无论是否包含逐字都会转换
        // 由于 LRClib 本身是公益网站不能强求每份歌词至每行字都包含逐字，因此必须在转换上做统一处理
        lyric.setHasKaraokeLyric(true);
        lyric.setKaraokeLyric(karaokeLrc);

        log.info("LRCLib 歌词获取成功");

        return lyric;
    }


    /**
     * 发送 GET 请求
     *
     * @param url 请求 URL
     * @return 响应 JSON 字符串
     */
    private String sendGetRequest(String url) throws Exception {
        URL parsedUrl = new URL(url);
        String host = parsedUrl.getHost();
        String referer = parsedUrl.getProtocol() + "://" + host + "/";

        Connection.Response response = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/63.0.3239.132 Safari/537.36")
                .header("Accept", "*/*")
                .header("Cache-Control", "no-cache")
                .header("Connection", "keep-alive")
                .header("Host", host)
                .header("Referer", referer)
                .method(Connection.Method.GET)
                .ignoreContentType(true)
                .timeout(10000)
                .execute();

        return response.body();
    }
}
