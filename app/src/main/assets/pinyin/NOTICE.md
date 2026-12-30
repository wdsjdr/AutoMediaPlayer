# 拼音数据资产说明 / Pinyin Assets NOTICE

本目录随 APK 打包，供车载媒体播放器的「虚拟键盘 + 拼音检索」使用。
**本目录数据仅用于本地拼音输入与检索，不联网。**

## 1. 数据来源与许可

| 文件 | 来源 | 版本 | 许可 |
| --- | --- | --- | --- |
| `pinyin_chars.tsv`（汉字读音） | [mozillazg/pinyin-data](https://github.com/mozillazg/pinyin-data) | v0.16.1 | MIT |
| `pinyin_words.tsv`（词组全拼） | [mozillazg/phrase-pinyin-data](https://github.com/mozillazg/phrase-pinyin-data) | v0.20.1 | MIT |
| 词频列（两文件第三列） | [fxsjy/jieba](https://github.com/fxsjy/jieba) | — | MIT |

原始许可全文见 `licenses/`：

- `licenses/pinyin-data-MIT.txt` ← `pinyin-data` 的 LICENSE
- `licenses/phrase-pinyin-data-MIT.txt` ← `phrase-pinyin-data` 的 LICENSE
- `licenses/jieba-MIT.txt` ← `jieba` 的 LICENSE

MIT 许可允许在保留版权与许可声明的前提下商用与再分发；本文件与 `licenses/`
目录即为此声明。

## 2. 文件格式与用途

### `pinyin_words.tsv`

- 大小 1,011,501 B，43,554 行；UTF-8（无 BOM），LF 换行，字段以 TAB 分隔。
- 格式：`全拼<TAB>词<TAB>词频`
- 例：`yige	一个	142747`
- 已按词频降序预排（运行时 [PinyinDictionary] 会再按全拼排序以支持二分前缀查找）。
- 用途：输入 `yig` 时给出「一个」这类词候选；也用于标题「最长词优先」分词注音。

### `pinyin_chars.tsv`

- 大小 515,870 B，44,440 行；UTF-8（无 BOM），LF 换行，字段以 TAB 分隔。
- 格式：`汉字<TAB>拼音1/拼音2/...<TAB>字频`，多音字最多 4 读。
- 例：`了	le/liao	883634`
- 含 BMP 之外的扩展区汉字（部分首列是 2 个 UTF-16 单元的代理对）。
- 字频为 0 的条目多为生僻字 / 扩展区字，仍保留以便完整覆盖。
- 用途：单字读音查询、多音字处理、标题注音与首字母生成。

## 3. 生成日期与统计

- 生成日期：2026-12-09
- 词条：43,554（2–4 字词占 99%，另有 5–8 字长词 426 条）
- 汉字：44,440（其中多音字 6,996 个）
- 单字读音条目（汉字 × 读音展开）：53,015 条

## 4. 更新方式

重新生成时替换上述两个 TSV，保持列顺序与 UTF-8 编码不变即可；
解析器对列数不足、词频非数字、空行、BOM 均已容错，不会因脏行崩溃。
