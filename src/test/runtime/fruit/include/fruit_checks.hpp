#pragma once
// Functions over the user's fruit_store_types.hpp (the banana provider's types): each reads or writes fields at
// the offsets this C++ compiler gives them, so Java must lay the structs out the same way.
#include "fruit_store_types.hpp"

extern "C" double pizzaSum(const Pizza* pizza);
extern "C" void pizzaFill(Pizza* pizza, double seed);
extern "C" double sysTrackSum(const SysTrack* track);
extern "C" void sysTrackFill(SysTrack* track);
extern "C" double sysTrAddSum(const SysTrAdd* add);
extern "C" double loggerSum(const SALogger* logger);
extern "C" double udpSum(const UDPChannel* channel);
