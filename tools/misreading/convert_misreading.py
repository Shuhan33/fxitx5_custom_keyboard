#!/usr/bin/env python3
"""Convert personal Rime misreading sources into the slei table format."""
import argparse
from collections import Counter
import hashlib
from pathlib import Path
import re
import unicodedata

ROOT = Path(__file__).resolve().parents[2]
# Embedded from libime's non-fuzzy pinyin map; v denotes ?.
SYLLABLES = set("""a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bong bu ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die din ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve m ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu n na nai nan nang nao ne nei nen neng ng ni nia nian niang niao nie nin ning niu nong nou nu nuan nun nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun r ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wong wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo""".split())
TONE = set("\u0304\u0301\u030c\u0300")
HAN = re.compile(r"^[\u3400-\u9fff]+$")
LUA = re.compile(r'^\s*\["([^"\\]+)"\]\s*=\s*\{\s*text\s*=\s*"([^"\\]+)"\s*,\s*comment\s*=\s*"([^"\\]+)"\s*[,}]')

def base(s):
    # Preserve diaeresis while removing tone marks.
    n = unicodedata.normalize("NFD", s.lower())
    n = ''.join(c for c in n if c not in TONE)
    return unicodedata.normalize('NFC', n).replace('?', 'v')

def valid(s):
    n = unicodedata.normalize('NFD', s.lower())
    return base(s) in SYLLABLES and all(c.isascii() and c.isalpha() or c in TONE or c == '\u0308' for c in n) and sum(c in TONE for c in n) <= 1

def has_tone(s):
    return any(c in TONE for c in unicodedata.normalize('NFD', s))

def parse(word, wrong, comment, wrong_toned):
    w = wrong.split()
    if not HAN.fullmatch(word) or len(word) != len(w):
        return None, 'word_length'
    if not all(valid(x) for x in w):
        return None, 'invalid_wrong'
    comment = comment.strip()
    # Whole-word pronunciation, including unmarked neutral syllables.
    c = comment.split()
    if len(c) == len(w) and all(valid(x) for x in c):
        correct = c
    else:
        # Parenthesized pronunciation must annotate the same written word.
        matches = list(re.finditer(r'([\u3400-\u9fff])\(([^()]+)\)', comment))
        if matches:
            stripped = re.sub(r'\(([^()]+)\)', '', comment)
            if stripped != word:
                return None, 'spelling_or_label'
            if not wrong_toned:
                return None, 'missing_tones'
            positions = {len(re.sub(r'\([^()]+\)', '', comment[:m.start()])) for m in matches}
            if any(not has_tone(x) for i, x in enumerate(w) if i not in positions):
                return None, 'missing_tones'
            correct = w.copy()
            for m in matches:
                reading = m.group(2).strip()
                if not valid(reading) or not has_tone(reading):
                    return None, 'invalid_correct'
                pos = len(re.sub(r'\([^()]+\)', '', comment[:m.start()]))
                correct[pos] = reading
        elif len(c) == 1 and valid(c[0]) and has_tone(c[0]) and len(w) == 1:
            correct = c
        else:
            return None, 'ambiguous_or_label'
    if not all(valid(x) for x in correct):
        return None, 'invalid_correct'
    if [base(x) for x in w] == [base(x) for x in correct]:
        return None, 'same_reading'
    return ("'".join(map(base, correct)), ' '.join(correct), "'".join(map(base, w))), None

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('bundled', type=Path, help='path to bundled slei_misreading.txt')
    args = ap.parse_args()
    bundled = {line.split('\t')[0] for line in args.bundled.read_text(encoding='utf8').splitlines() if line and not line.startswith('#')}
    src = ROOT / 'local-data/misreading-src'
    rows = []
    for line in (src / 'wanxiang-cuoyin.dict.yaml').read_text(encoding='utf8').splitlines():
        fields = line.split('\t')
        if len(fields) >= 4 and not line.startswith('#'):
            rows.append(('wanxiang', fields[0], fields[1], fields[3], True))
    for line in (src / 'rime-ice-corrector.lua').read_text(encoding='utf8').splitlines():
        m = LUA.match(line)
        if m:
            wrong, word, comment = m.groups()
            rows.append(('rime-ice', word, wrong, comment, False))
    counts = {name: Counter() for name in ('wanxiang', 'rime-ice')}
    entries = {}
    for source, word, wrong, comment, wrong_toned in rows:
        if word in bundled:
            counts[source]['bundled_word'] += 1
            continue
        result, reason = parse(word, wrong, comment, wrong_toned)
        if reason:
            counts[source][reason] += 1
            continue
        correct, reading, wrong_code = result
        if word in entries and entries[word][:2] != (correct, reading):
            counts[source]['conflicting_correct'] += 1
            continue
        if word not in entries:
            entries[word] = (correct, reading, set())
        if wrong_code in entries[word][2]:
            counts[source]['duplicate'] += 1
            continue
        entries[word][2].add(wrong_code)
        counts[source]['kept'] += 1
    body = ''.join(f"{word}\t{correct}\t{reading}\t{'|'.join(sorted(wrong))}\n" for word, (correct, reading, wrong) in sorted(entries.items()))
    digest = hashlib.sha256(body.encode('utf8')).hexdigest()
    header = (f'# content-sha256: {digest}\n'
              '# Sources: wanxiang-cuoyin.dict.yaml (CC-BY-4.0); rime-ice-corrector.lua (GPL-3.0).\n'
              '# Personal use only; not redistributed.\n'
              f'# words: {len(entries)}; wrong readings: {sum(len(v[2]) for v in entries.values())}\n')
    output = ROOT / 'local-data/slei_misreading_extra.txt'
    output.write_text(header + body, encoding='utf8', newline='\n')
    for source, c in counts.items():
        print(source + ': ' + ', '.join(f'{k}={v}' for k, v in sorted(c.items())))
    print(f'output: {output}; words={len(entries)}; sha256={digest}')

if __name__ == '__main__':
    main()
