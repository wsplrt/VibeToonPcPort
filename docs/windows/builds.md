# Готовые сборки в репозитории

Портативные сборки Windows x64 лежат не в git-дереве, а в **Releases** этого репозитория:
<https://github.com/wsplrt/VibeToonPcPort/releases>

Причина: архив ~80 МиБ. В git он раздувал бы историю на каждый билд, а GitHub отклоняет
файлы больше 100 МиБ. Релиз же принадлежит репозиторию, постоянный (артефакты прогонов
Actions живут 90 дней) и качается одной ссылкой.

## Как публикуется

Отдельного workflow нет: публикация живёт в уже зарегистрированном
`.github/workflows/sprint1-native.yml` («Sprint 1 Windows build»), потому что GitHub
регистрирует `workflow_dispatch` только у файлов с ветки по умолчанию. Заполненный вход
`publish_run_id` выключает обычную сборку и запускает только job `publish`:

1. берёт артефакт `vibetoon-experimental-windows-x64-portable` у указанного прогона;
2. создаёт релиз `build-<run_id>` (или дополняет существующий) и прикладывает zip.

По просьбе («загрузи последний билд в репозиторий») запуск:

```bash
# опубликовать конкретный прогон (он же — последний успешный на момент раунда 8)
gh workflow run sprint1-native.yml --ref arena/58f256bc-vibetoonpcport -f publish_run_id=48757265202
# свой тег и заметка:
gh workflow run sprint1-native.yml --ref arena/58f256bc-vibetoonpcport \
  -f publish_run_id=48757265202 -f publish_tag=build-48757265202 \
  -f publish_notes="раунд 8: колесо, хоткеи, плавный ресайз"
```

Список: `gh release list`, скачивание: `gh release download build-<run_id>`.

## Текущий релиз

| Релиз | Прогон | Содержимое |
| --- | --- | --- |
| `build-48757265202` | [48757265202](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48757265202) | `VibeToonPreview-portable-windows-x64.zip` (раунд 8, коммит `3b24ac9`) |

Диагностика (`sprint1-diagnostics`) остаётся в артефактах прогона — она нужна только при разборе
проблем и весит немного.
