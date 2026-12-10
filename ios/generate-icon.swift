import AppKit
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

// Match the standalone Android application's dark blue folder/play mark.
let size = 1024
let c = CGContext(data:nil,width:size,height:size,bitsPerComponent:8,bytesPerRow:size*4,space:CGColorSpace(name:CGColorSpace.sRGB)!,bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue)!
c.translateBy(x:0,y:CGFloat(size))
c.scaleBy(x:CGFloat(size)/108,y:-CGFloat(size)/108)
func color(_ rgb:UInt32)->CGColor { CGColor(red:CGFloat((rgb>>16)&255)/255,green:CGFloat((rgb>>8)&255)/255,blue:CGFloat(rgb&255)/255,alpha:1) }
c.setFillColor(color(0x0A1932));c.fill(CGRect(x:0,y:0,width:108,height:108))
c.setFillColor(color(0x173F75));c.addPath(CGPath(roundedRect:CGRect(x:14,y:14,width:80,height:80),cornerWidth:6,cornerHeight:6,transform:nil));c.fillPath()
func polygon(_ points:[CGPoint],_ rgb:UInt32){
    c.setFillColor(color(rgb));c.beginPath();c.move(to:points[0]);for p in points.dropFirst(){c.addLine(to:p)};c.closePath();c.fillPath()
}
polygon([CGPoint(x:22,y:35),CGPoint(x:45,y:35),CGPoint(x:51,y:42),CGPoint(x:86,y:42),CGPoint(x:86,y:78),CGPoint(x:22,y:78)],0x64D9FF)
polygon([CGPoint(x:48,y:47),CGPoint(x:70,y:60),CGPoint(x:48,y:73)],0x10284E)
let output=URL(fileURLWithPath:"Sources/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
let dest=CGImageDestinationCreateWithURL(output as CFURL,UTType.png.identifier as CFString,1,nil)!
CGImageDestinationAddImage(dest,c.makeImage()!,nil)
precondition(CGImageDestinationFinalize(dest))
