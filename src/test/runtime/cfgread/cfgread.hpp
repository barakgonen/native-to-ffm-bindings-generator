#pragma once
// A provider that opens its configuration by a relative path, in the working directory: settings.cfg, and
// tables/a.txt. It reads settings.cfg when it is loaded too (a static initializer).
int configValue();      // the number in ./settings.cfg now; -1 if there is none
int configAtLoad();     // the number ./settings.cfg had when the library was loaded; -1 if there was none
int tableValue();       // the number in ./tables/a.txt; -1 if there is none
