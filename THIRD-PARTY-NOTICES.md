# Third-party notices

PolkuSync is licensed under the MIT License (see `LICENSE`). Parts of it are
based on the work of others.

## harbour-suuntosync

https://github.com/jarnose/harbour-suuntosync (MIT License)

The Bluetooth protocol ("Whiteboard" framing, handshake, logbook paths), the
SBEM container format, the layout of the FIT export and the table of activity
types were learned and in part ported from this project. Files that derive
from it say so in their header: `src/suunto/whiteboard.py`, `sbem.py`,
`fit.py`, `activities.py`, `ble.py` and their Kotlin counterparts in
`android/core/src/main/kotlin/polkusync/core/` (`Frames.kt`, `Whiteboard.kt`,
`Sbem.kt`, `Fit.kt`, `Activities.kt`).

```
MIT License

Copyright (c) 2026 Jarno

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## heatshrink

https://github.com/atomicobject/heatshrink (ISC License), by Scott Vokes

The watch compresses workout data with heatshrink. `src/suunto/heatshrink.py`
and `android/core/src/main/kotlin/polkusync/core/Heatshrink.kt` are independent
decoders for that format; no heatshrink source code is included.

## Gradle Wrapper

`android/gradlew`, `android/gradlew.bat` and
`android/gradle/wrapper/gradle-wrapper.jar` are the unmodified Gradle Wrapper
(Apache License 2.0, https://gradle.org).

## Data used at run time

Map tiles and place names come from OpenStreetMap services and are
© OpenStreetMap contributors (ODbL, https://www.openstreetmap.org/copyright).
The optional topographic layer is © OpenTopoMap (CC-BY-SA). The optional
cycling map is CyclOSM, served by OpenStreetMap France. The optional route
overlays (hiking, cycling, mountain biking) are from Waymarked Trails
(CC BY-SA 3.0 DE, https://waymarkedtrails.org). None of this is part of this
repository; the app shows the attribution on the map.
