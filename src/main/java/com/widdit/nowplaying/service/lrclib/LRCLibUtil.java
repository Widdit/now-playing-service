package com.widdit.nowplaying.service.lrclib;

import cn.hutool.core.convert.Convert;
import cn.hutool.core.lang.Dict;
import cn.hutool.setting.yaml.YamlUtil;
import com.widdit.nowplaying.util.ZhConverter;
import com.widdit.nowplaying.util.lyric.model.LyricLine;
import com.widdit.nowplaying.util.lyric.model.LyricSyllable;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

public class LRCLibUtil {
    public List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> lyricLines = new ArrayList<>();
        if (lrc == null || lrc.isEmpty()) {
            return lyricLines;
        }

        Dict dict = YamlUtil.load(new StringReader(lrc));
        if (dict == null) {
            return lyricLines;
        }

        List<Dict> lines = Convert.toList(Dict.class, dict.get("lines"));

        for (int lineIdx = 0; lineIdx < lines.size(); lineIdx++) {
            Dict line = lines.get(lineIdx);

            // 获取行起始时间，缺失则跳过异常行
            Long start = line.getLong("start_ms");
            if (start == null) {
                continue;
            }

            // 获取行结束时间，若缺失则尝试取下一行的 start，最后一行给默认 3000ms
            Long end = line.getLong("end_ms");
            if (end == null) {
                if (lineIdx + 1 < lines.size()) {
                    Long nextLineStart = lines.get(lineIdx + 1).getLong("start_ms");
                    end = (nextLineStart != null) ? nextLineStart : (start + 3000L);
                } else {
                    end = start + 3000L;
                }
            }

            LyricLine lyricLine = new LyricLine();
            lyricLine.setStartTime(start);
            lyricLine.setDuration(Math.max(0L, end - start));

            // 解析音节列表
            List<Dict> words = Convert.toList(Dict.class, line.get("words"));
            List<LyricSyllable> syllables = new ArrayList<>();

            if (words != null && !words.isEmpty()) {
                for (int i = 0; i < words.size(); i++) {
                    Dict word = words.get(i);

                    Long wordStart = word.getLong("start_ms");
                    if (wordStart == null) {
                        continue;
                    }

                    Long wordEnd = word.getLong("end_ms");
                    if (wordEnd == null) {
                        if (i + 1 < words.size()) {
                            Long nextWordStart = words.get(i + 1).getLong("start_ms");
                            wordEnd = (nextWordStart != null) ? nextWordStart : wordStart;
                        } else {
                            wordEnd = end; // 此时 end 已保证非 null
                        }
                    }

                    LyricSyllable syllable = new LyricSyllable();
                    String filtered = ZhConverter.toSimplified(word.getStr("text"));
                    syllable.setWord(filtered);
                    syllable.setStartTime(wordStart);
                    syllable.setDuration(Math.max(0L, wordEnd - wordStart));

                    syllables.add(syllable);
                }
            } else {
                // 兜底：如果某行没有 words（纯逐行歌词），将整行文本作为一个音节放入
                LyricSyllable fallbackSyllable = new LyricSyllable();
                String filtered = ZhConverter.toSimplified(line.getStr("text"));
                fallbackSyllable.setWord(filtered);
                fallbackSyllable.setStartTime(start);
                fallbackSyllable.setDuration(lyricLine.getDuration());
                syllables.add(fallbackSyllable);
            }

            // 将解析好的音节列表绑定到当前行对象
            lyricLine.setSyllables(syllables);
            lyricLines.add(lyricLine);
        }

        return lyricLines;
    }
}
