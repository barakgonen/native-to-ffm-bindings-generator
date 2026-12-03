// fruit_store.hpp - the provider's C++ header (stand-in for the real one).
// (In the generator's tests: each struct under #ifndef typedef_<name>, as the provider's real header has them.)
// The store's functions have C linkage (extern "C"); they take single fruits by reference and the store's
// arrays as pointers. The functions in namespace fruitstore have C++ linkage. Some functions throw C++ exceptions.
#pragma once

#define FRUIT_API __attribute__((visibility("default")))

#define STORE_CAPACITY 500           // elements in each of the three arrays
#define NAME_LEN 16
#define MAX_SEEDS 5

#define REQ_RESET 0                  // updateStore: empty the three arrays
#define REQ_ADD   1                  // updateStore: store orange, banana, strawberry: a fruit with the id of a
                                     // stored one replaces it; an empty fruit (id 0) leaves its array as it is
#define REQ_LAST  2                  // updateStore: copy the last stored fruit of each kind back

#define STORE_FULL    (-1)           // add*: no empty slot left
#define STORE_INVALID (-2)           // add*: fruit id 0

#ifndef typedef_Point
#define typedef_Point
struct Point {
    double x;
    double y;
};
#endif

enum Ripeness { GREEN, YELLOW, BROWN };

#ifndef typedef_Orange
#define typedef_Orange
struct Orange {
    int id;                          // 0 = empty slot
    double weight;
    int segments;
    char variety[NAME_LEN];
};
#endif

#ifndef typedef_Banana
#define typedef_Banana
struct Banana {
    int id;                          // 0 = empty slot
    double weight;
    Ripeness ripeness;
    Point position;
    Point* origin;
    int seeds[MAX_SEEDS];
    char name[NAME_LEN];
};
#endif

#ifndef typedef_Strawberry
#define typedef_Strawberry
struct Strawberry {
    int id;                          // 0 = empty slot
    double weight;
    Ripeness ripeness;
    char farm[NAME_LEN];
};
#endif

#ifndef typedef_Pizza
#define typedef_Pizza
typedef struct {
    double time;
    double portSrc;
    double portDes;
    double data[5];
    double nEffectifveLen;
    double Dataa[8000];
} Pizza;
#endif

#ifndef typedef_SALogger
#define typedef_SALogger
typedef struct {
    double sizeOfLoggerBuffer;
    double* nEffectiveLoggerBuffer;
    double* needToFlushFlag;
    double* pLoggerData;
} SALogger;
#endif


#ifndef typedef_SysTrack
#define typedef_SysTrack
typedef struct SysTrack {
    int a1;
    int b2;
    double c3;
    int e4;
    double f5;
    double a6;
    double b7;
    int c8;
    double e9;
    int f10[3];
    double a11;
    double b12;
    double c13;
    double e14;
    double f15;
    double a16;
    double b17;
    double c18;
    double e19;
    double f20[20];
    double a21;
    double b22;
    double c23;
    double e24;
    double f25;
    double a26;
    double b27;
    double c28;
    double e29;
    double f30[60];
    int ba11;
    int b21;
    double c31;
    int e41;
    double f51;
    double a61;
    double b71;
    int c81;
    double e91;
    int f110[3];
    double a111;
    double b121;
    double c131;
    double e141;
    double f151;
    double a161;
    double b171;
    double c181;
    double e191;
    double f201[20];
    double a211;
    double b221;
    double c231;
    double e241;
    double f251;
    double a261;
    double b271;
    double c281;
    double e291;
    double f301[60];
    int aa1;
    int ab2;
    double ac3;
    int ae4;
    double af5;
    double aa6;
    double ab7;
    int ac8;
    double ae9;
    int af10[3];
    double aa11;
    double ab12;
    double ac13;
    double ae14;
    double af15;
    double aa16;
    double ab17;
    double ac18;
    double ae19;
    double af20[20];
    double aa21;
    double ab22;
    double ac23;
    double ae24;
    double af25;
    double aa26;
    double ab27;
    double ac28;
    double ae29;
    double af30[60];
    int baa11;
    int ab21;
    double ac31;
    int ae41;
    double af51;
    double aa61;
    double ab71;
    int ac81;
    double ae91;
    int af110[3];
    double aa111;
    double ab121;
    double ac131;
    double ae141;
    double af151;
    double aa161;
    double ab171;
    double ac181;
    double ae191;
    double af201[20];
    double aa211;
    double ab221;
    double ac231;
    double ae241;
    double af251;
    double aa261;
    double ab271;
    double ac281;
    double ae291;
    double af301[60];
    int llla1;
    int lllb2;
    double lllc3;
    int llle4;
    double lllf5;
    double llla6;
    double lllb7;
    int lllc8;
    double llle9;
    int lllf10[3];
    double llla11;
    double lllb12;
    double lllc13;
    double llle14;
    double lllf15;
    double llla16;
    double lllb17;
    double lllc18;
    double llle19;
    double lllf20[20];
    double llla21;
    double lllb22;
    double lllc23;
    double llle24;
    double lllf25;
    double llla26;
    double lllb27;
    double lllc28;
    double llle29;
    double lllf30[60];
    int kllla11;
    int lllb21;
    double lllc31;
    int llle41;
    double lllf51;
    double llla61;
    double lllb71;
    int lllc81;
    double llle91;
    int lllf110[3];
    double llla111;
    double lllb121;
    double lllc131;
    double llle141;
    double lllf151;
    double llla161;
    double lllb171;
    double lllc181;
    double llle191;
    double lllf201[20];
    double llla211;
    double lllb221;
    double lllc231;
    double llle241;
    double lllf251;
    double llla261;
    double lllb271;
    double lllc281;
    double llle291;
    double lllf301[60];
    int lllaa1;
    int lllab2;
    double lllac3;
    int lllae4;
    double lllaf5;
    double lllaa6;
    double lllab7;
    int lllac8;
    double lllae9;
    int lllaf10[3];
    double klllaa11;
    double lllab12;
    double lllac13;
    double lllae14;
    double lllaf15;
    double lllaa16;
    double lllab17;
    double lllac18;
    double lllae19;
    double lllaf20[20];
    double lllaa21;
    double lllab22;
    double lllac23;
    double lllae24;
    double lllaf25;
    double lllaa26;
    double lllab27;
    double lllac28;
    double lllae29;
    double lllaf30[60];
    int lllaa11;
    int alllb21;
    double lllac31;
    int lllae41;
    double lllaf51;
    double lllaa61;
    double lllab71;
    int lllac81;
    double lllae91;
    int lllaf110[3];
    double lllaa111;
    double lllab121;
    double lllac131;
    double lllae141;
    double lllaf151;
    double lllaa161;
    double lllab171;
    double lllac181;
    double lllae191;
    double lllaf201[20];
    double lllaa211;
    double lllab221;
    double lllac231;
    double lllae241;
    double lllaf251;
    double lllaa261;
    double lllab271;
    double lllac281;
    double lllae291;
    double lllaf301[60];
    double llljjae191;
    double llljjaf201[20];
    double llljjaa211;
    double llljjab221;
    double llljjac231;
    double llljjae241;
    double llljjaf251;
    double llljjaa261;
    double llljjab271;
    double llljjac281;
    double llljjae291;
    double jjaf301[60];
} SysTrack;
#endif

#ifndef typedef_SysTrAdd_MH
#define typedef_SysTrAdd_MH
typedef struct {
    double a[4];
    double b[4];
    double c[5];
    double f[10];
    double g[10];
    double k;
    double w;
    double x[3];
} SysTrAdd_MH;
#endif

#ifndef typedef_SysTrAdd
#define typedef_SysTrAdd
typedef struct {
    SysTrAdd_MH MH[15];
} SysTrAdd;
#endif


#ifndef typedef_UDPChannel_Single
#define typedef_UDPChannel_Single
typedef struct {
    double Data[250];
    int Length;
} UDPChannel_Single;
#endif

typedef struct {
    UDPChannel_Single Main;
    UDPChannel_Single MH[15];
} UDPChannel;