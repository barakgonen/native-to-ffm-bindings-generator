#ifndef UDP_H
#define UDP_H
/* Anonymous structs named by typedef, one inside the other, an array of 15 of them: 32 KB. */
typedef struct {
    double Data[250];
    int Length;
} UDPChannel_Single;

typedef struct {
    UDPChannel_Single Main;
    UDPChannel_Single MH[15];
} UDPChannel;

#ifdef __cplusplus
extern "C" {
#endif
double udpChecksum(const UDPChannel* channel);
void udpFill(UDPChannel* channel, int seed);
#ifdef __cplusplus
}
#endif
#endif
