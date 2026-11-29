// libtelemetry.so, the provider library: needs libtelemetry_math.so.1 (and, through it, libtelemetry_base.so.2).
#include "telemetry.hpp"

namespace telemetry_math {
double mean(const double* values, int count, int max);
double calibrate(double value);
}

double mean(const Reading& reading) {
    return telemetry_math::mean(reading.samples, reading.count, TELEMETRY_MAX_SAMPLES);
}

double calibrated(double value) { return telemetry_math::calibrate(value); }
