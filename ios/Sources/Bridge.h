#import <UIKit/UIKit.h>
NS_ASSUME_NONNULL_BEGIN
@interface USBPlayer : NSObject
@property(nonatomic,readonly) UIView *surface;
@property(nonatomic,copy,nullable) void (^onEnd)(void);
@property(nonatomic,readonly) BOOL playing;
@property(nonatomic,readonly) float progress;
@property(nonatomic,readonly) NSArray<NSString *> *subtitles;
@property(nonatomic,readonly) NSArray<NSString *> *audio;
- (void)loadURL:(NSURL *)url delay:(NSInteger)ms NS_SWIFT_NAME(load(url:delay:));
- (void)toggle;
- (void)seek:(float)p;
- (void)delayMS:(NSInteger)ms;
- (void)subtitle:(NSInteger)i;
- (void)audioTrack:(NSInteger)i;
- (void)stop;
@end
NS_ASSUME_NONNULL_END
