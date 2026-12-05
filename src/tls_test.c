__thread char tls_pad[64] __attribute__((aligned(64)));
int main(void){tls_pad[0]=1;return tls_pad[0]-1;}
