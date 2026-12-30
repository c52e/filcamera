// Keep integer component addressing at existing algorithm boundaries. Each
// channel has an independent texel, including transposed and strided passes.
ivec3 fcCoord(uint component,uint width) {
    uint pixel=component/3u;
    return ivec3(pixel%width,pixel/width,component%3u);
}
#define FC_AT(img,i) fcCoord(uint(i),uint(imageSize(img).x))
#define FC_READ(img,i) imageLoad(img,FC_AT(img,i)).x
#define FC_WRITE(img,i,value) imageStore(img,FC_AT(img,i),vec4(value))
