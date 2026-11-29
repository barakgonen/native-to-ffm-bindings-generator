#pragma once
// The provider's API: libtelemetry.so. It computes with libtelemetry_math.so.1, which takes its calibration and
// its range checks from libtelemetry_base.so.2.

#define TELEMETRY_MAX_SAMPLES 16

struct Reading {
    int sensorId;
    int count;
    double samples[TELEMETRY_MAX_SAMPLES];
};

/// The mean of the first count samples. Throws std::invalid_argument when count is not 1..TELEMETRY_MAX_SAMPLES.
double mean(const Reading& reading);

/// The value, calibrated.
double calibrated(double value);
