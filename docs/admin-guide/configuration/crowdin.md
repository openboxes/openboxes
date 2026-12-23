

## What is Crowdin?
Crowdin is a cloud-based localization management platform used for translating and managing 
multilingual content in OpenBoxes. It provides tools for collaborative translation, automation, 
and integration with development workflows.

## Configuration
Crowdin's In-Context Localization feature allows translators to input translations while working 
directly in the app. It is disabled by default and can be configured with the following properties.

```yaml
openboxes:
    crowdin:
        inContextLocalization:
            enabled: false
            locale: 'ach'
```

* `enabled` – whether users can enter Translation Mode. Defaults to `false`.
* `locale` – the pseudo-locale used to load the Crowdin translation bundle. Defaults to `'ach'`.

!!! note

    The Crowdin locale (by default `'ach'`, Acholi) is a pseudo-locale reserved for the 
    In-Context Localization feature. It is not a real supported locale and must not be listed 
    in `openboxes.locale.supportedLocales`.

## Customization 

!!! tip

    In order to enable the Crowdin integration set `openboxes.crowdin.inContextLocalization.enabled`
    to `true`. When the feature is disabled, users cannot enter Translation Mode and the related 
    links are not shown.

    ```yaml
    openboxes:
        crowdin:
            inContextLocalization:
                enabled: true
    ```
