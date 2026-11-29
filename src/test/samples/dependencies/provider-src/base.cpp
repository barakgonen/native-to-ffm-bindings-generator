// libtelemetry_base.so.2: needs only the system.
#include <stdexcept>
#include <string>

namespace telemetry_base {
double factor() { return 2.0; }
void checkCount(int count, int max) {
    if (count < 1 || count > max) {
        throw std::invalid_argument("count " + std::to_string(count) + " is not 1.." + std::to_string(max));
    }
}
}
