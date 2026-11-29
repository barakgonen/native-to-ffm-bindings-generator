// libtelemetry_math.so.1: needs libtelemetry_base.so.2.
namespace telemetry_base {
double factor();
void checkCount(int count, int max);
}

namespace telemetry_math {
double mean(const double* values, int count, int max) {
    telemetry_base::checkCount(count, max);
    double sum = 0;
    for (int i = 0; i < count; i++) sum += values[i];
    return sum / count;
}
double calibrate(double value) { return value * telemetry_base::factor(); }
}
