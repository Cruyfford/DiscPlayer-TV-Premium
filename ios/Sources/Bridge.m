#import "Bridge.h"
#import <MobileVLCKit/MobileVLCKit.h>
@interface USBPlayer () <VLCMediaPlayerDelegate>
@property(nonatomic,strong) VLCMediaPlayer *vlc;
@property(nonatomic,readwrite,strong) UIView *surface;
@property(nonatomic) NSInteger offset;
@property(nonatomic) BOOL active;
@end
@implementation USBPlayer
- (instancetype)init {
    if((self=[super init])) {
        _surface=[UIView new];_surface.backgroundColor=UIColor.blackColor;
        _vlc=[VLCMediaPlayer new];_vlc.drawable=_surface;_vlc.delegate=self;
    }
    return self;
}
- (void)loadURL:(NSURL *)url delay:(NSInteger)ms {
    self.active=NO;[self.vlc stop];self.offset=ms;
    VLCMedia *media=[VLCMedia mediaWithURL:url];
    NSString *stem=url.URLByDeletingPathExtension.lastPathComponent;
    NSArray *siblings=[[NSFileManager defaultManager] contentsOfDirectoryAtURL:url.URLByDeletingLastPathComponent includingPropertiesForKeys:nil options:NSDirectoryEnumerationSkipsHiddenFiles error:NULL];
    for(NSURL *sub in siblings){
        if(![@[@"srt",@"ass",@"ssa",@"vtt",@"sub",@"idx"] containsObject:sub.pathExtension.lowercaseString])continue;
        if([sub.URLByDeletingPathExtension.lastPathComponent isEqualToString:stem]||[sub.lastPathComponent hasPrefix:[stem stringByAppendingString:@"."]]){
            [media addOption:[@"sub-file=" stringByAppendingString:sub.path]];break;
        }
    }
    self.vlc.media=media;self.active=YES;[self.vlc play];
}
- (BOOL)playing{return self.vlc.isPlaying;}
- (float)progress{return self.vlc.position;}
- (NSArray<NSString *> *)subtitles{return self.vlc.videoSubTitlesNames?:@[];}
- (NSArray<NSString *> *)audio{return self.vlc.audioTrackNames?:@[];}
- (void)toggle{if(self.vlc.isPlaying)[self.vlc pause];else [self.vlc play];}
- (void)seek:(float)p{self.vlc.position=p;}
- (void)delayMS:(NSInteger)ms{self.offset=ms;self.vlc.currentVideoSubTitleDelay=ms*1000;}
- (void)subtitle:(NSInteger)i{NSArray *a=self.vlc.videoSubTitlesIndexes;if(i>=0&&i<a.count)self.vlc.currentVideoSubTitleIndex=[a[i] intValue];}
- (void)audioTrack:(NSInteger)i{NSArray *a=self.vlc.audioTrackIndexes;if(i>=0&&i<a.count)self.vlc.currentAudioTrackIndex=[a[i] intValue];}
- (void)mediaPlayerStateChanged:(NSNotification *)n{
    if(!self.active)return;
    if(self.vlc.state==VLCMediaPlayerStatePlaying)[self delayMS:self.offset];
    if(self.vlc.state==VLCMediaPlayerStateEnded){self.active=NO;dispatch_async(dispatch_get_main_queue(),^{if(self.onEnd)self.onEnd();});}
}
- (void)stop{self.active=NO;self.onEnd=nil;[self.vlc stop];}
@end
