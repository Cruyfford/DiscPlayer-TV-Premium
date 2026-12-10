import AppKit
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

// Original DiscPlayer-TV Premium launcher PNG, copied verbatim from the Android xxhdpi resource.
let source = URL(fileURLWithPath:"OriginalDiscPlayerIcon.png")
let src = CGImageSourceCreateWithURL(source as CFURL,nil)!
let original = CGImageSourceCreateImageAtIndex(src,0,nil)!
let size = 1024
let c = CGContext(data:nil,width:size,height:size,bitsPerComponent:8,bytesPerRow:size*4,space:CGColorSpace(name:CGColorSpace.sRGB)!,bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue)!
c.setFillColor(CGColor(red:8.0/255,green:11.0/255,blue:21.0/255,alpha:1))
c.fill(CGRect(x:0,y:0,width:size,height:size))
c.interpolationQuality = .high
let scale = min(CGFloat(size)/CGFloat(original.width),CGFloat(size)/CGFloat(original.height))
let w = CGFloat(original.width)*scale, h = CGFloat(original.height)*scale
c.draw(original,in:CGRect(x:(CGFloat(size)-w)/2,y:(CGFloat(size)-h)/2,width:w,height:h))
let output=URL(fileURLWithPath:"Sources/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
let dest=CGImageDestinationCreateWithURL(output as CFURL,UTType.png.identifier as CFString,1,nil)!
CGImageDestinationAddImage(dest,c.makeImage()!,nil)
precondition(CGImageDestinationFinalize(dest))
print("Original DiscPlayer icon: \(original.width)x\(original.height) -> 1024x1024")
