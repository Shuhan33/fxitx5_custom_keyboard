# Personal misreading table

Place `wanxiang-cuoyin.dict.yaml` and `rime-ice-corrector.lua` in the ignored `local-data/misreading-src/` directory. Run from the repository root:

```sh
python -I tools/misreading/convert_misreading.py /path/to/fcitx5-chinese-addons/im/pinyin/slei_misreading.txt
```

Then build the APK locally. The generated `local-data/slei_misreading_extra.txt` and its third-party sources are personal data and must not be committed or redistributed. The optional APK asset is installed asynchronously outside Direct Boot; because the engine reads the table on startup, the first launch after installation may require restarting the keyboard. Without the asset, the existing user copy is kept.
