// The provider of runtime/fruit: the user's types, read and written at this compiler's offsets.
#include "fruit_checks.hpp"

extern "C" double pizzaSum(const Pizza* p) {
    return p->time + p->portSrc * 10 + p->portDes * 100 + p->data[4] * 1000 + p->nEffectifveLen * 10000
           + p->Dataa[0] * 100000 + p->Dataa[7999] * 1000000;
}

extern "C" void pizzaFill(Pizza* p, double seed) {
    p->time = seed;
    p->portSrc = seed + 1;
    p->portDes = seed + 2;
    for (int i = 0; i < 5; i++) p->data[i] = seed * 10 + i;
    p->nEffectifveLen = 8000;
    for (int i = 0; i < 8000; i++) p->Dataa[i] = i * 0.5;
}

extern "C" double sysTrackSum(const SysTrack* t) {
    return t->a1 + t->f10[2] * 2 + t->ba11 * 3 + t->baa11 * 4 + t->kllla11 * 5 + t->klllaa11 * 6 + t->lllaa11 * 7
           + t->alllb21 * 8 + t->llljjae191 * 9 + t->jjaf301[59] * 10;
}

extern "C" void sysTrackFill(SysTrack* t) {
    *t = SysTrack{};
    t->a1 = 1;
    t->ba11 = 2;
    t->baa11 = 3;
    t->kllla11 = 4;
    t->klllaa11 = 5.5;
    t->lllaa11 = 6;
    t->alllb21 = 7;
    t->jjaf301[59] = 8.5;
}

extern "C" double sysTrAddSum(const SysTrAdd* a) {
    double sum = 0;
    for (int i = 0; i < 15; i++) sum += a->MH[i].k * (i + 1) + a->MH[i].x[2];
    return sum + a->MH[14].a[3] * 1000;
}

extern "C" double loggerSum(const SALogger* l) {
    double sum = *l->nEffectiveLoggerBuffer + *l->needToFlushFlag * 10;
    for (int i = 0; i < static_cast<int>(l->sizeOfLoggerBuffer); i++) sum += l->pLoggerData[i];
    return sum;
}

extern "C" double udpSum(const UDPChannel* c) {
    return c->Main.Length + c->Main.Data[249] + c->MH[14].Length * 1000 + c->MH[14].Data[249] * 100;
}
