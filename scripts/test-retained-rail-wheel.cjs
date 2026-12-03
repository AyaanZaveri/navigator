const assert = require('node:assert/strict');
const {load}=require('./test-support/react-hooks.cjs');
const {installRetainedRailWheel}=load('lib/media/retained-rail-wheel.ts');
let listener, detached=false;
const viewport={
    scrollLeft:100, scrollWidth:7400,clientWidth:1000,
    addEventListener(type,fn,options){assert.equal(type,'wheel');assert.equal(options.passive,false);listener=fn;},
    removeEventListener(type,fn){assert.equal(type,'wheel');assert.equal(fn,listener);detached=true;},
};
const cleanup=installRetainedRailWheel(viewport);
function event(overrides){
    let prevented=false;
    listener({cancelable:true,defaultPrevented:false,deltaMode:0,deltaX:0,deltaY:0,ctrlKey:false,metaKey:false,shiftKey:false,
        preventDefault(){prevented=true;},...overrides});
    return prevented;
}
assert.equal(event({deltaX:620}),true);
assert.equal(viewport.scrollLeft,720,'Apply native wheel delta directly');
assert.equal(event({deltaX:-200,deltaY:20}),true);
assert.equal(viewport.scrollLeft,520);
assert.equal(event({deltaY:620}),false,'Vertical wheel events are left to the page');
assert.equal(event({deltaX:20,deltaY:30}),false,'Vertical-dominant diagonal passes through');
assert.equal(event({deltaX:80,ctrlKey:true}),false,'Do not intercept pinch zoom');
assert.equal(event({deltaX:80,cancelable:false}),false);
assert.equal(event({deltaY:2,shiftKey:true,deltaMode:1}),true);
assert.equal(viewport.scrollLeft,552);
assert.equal(event({deltaX:1,deltaMode:2}),true);
assert.equal(viewport.scrollLeft,1552);
viewport.scrollWidth=1000;
assert.equal(event({deltaX:200}),false,'A nonoverflowing row keeps normal wheel semantics');
cleanup();
assert.equal(detached,true);
console.log('PASS: synchronous macOS resume rail wheel, vertical and zoom pass-through, line/page deltas and listener cleanup');

class MockElement {
    constructor(scrollHeight, clientHeight, overflowY) { Object.assign(this,{scrollHeight,clientHeight,overflowY}); }
}
const {installRetainedHomeWheel}=load('lib/media/retained-rail-wheel.ts',{}, {HTMLElement:MockElement});
const page=Object.assign(new MockElement(5000,800,'auto'),{
    scrollTop:4200, ownerDocument:{defaultView:{getComputedStyle:target=>({overflowY:target.overflowY})}},
    addEventListener:viewport.addEventListener, removeEventListener:viewport.removeEventListener,
});
const rail=new MockElement(205,205,'hidden');
const menu=new MockElement(500,160,'auto');
detached=false;
const stopHome=installRetainedHomeWheel(page);
const pageEvent=(overrides)=>event({composedPath:()=>[rail,page],...overrides});
assert.equal(pageEvent({deltaY:-3900}),true,'Returning from the bottom uses the paint thread');
assert.equal(page.scrollTop,300);
assert.equal(pageEvent({deltaY:-600}),true);
assert.equal(page.scrollTop,0,'Scroll to the hero without overshooting');
assert.equal(pageEvent({deltaY:-100}),false,'Keep the native top-edge overscroll');
assert.equal(pageEvent({deltaY:20,deltaMode:1}),true);
assert.equal(page.scrollTop,320);
assert.equal(pageEvent({deltaY:1,deltaMode:2}),true);
assert.equal(page.scrollTop,1120);
assert.equal(pageEvent({deltaX:100,deltaY:20}),false,'Do not steal horizontal rail scrolling');
assert.equal(pageEvent({deltaY:100,shiftKey:true}),false);
assert.equal(pageEvent({deltaY:-100,defaultPrevented:true}),false);
assert.equal(pageEvent({deltaY:100,ctrlKey:true}),false);
assert.equal(pageEvent({deltaY:100,metaKey:true}),false);
assert.equal(pageEvent({deltaY:100,cancelable:false}),false);
assert.equal(pageEvent({deltaY:100,composedPath:()=>[menu,page]}),false,'A scrollable menu keeps its own wheel input');
assert.equal(page.scrollTop,1120);
assert.equal(pageEvent({deltaY:5000}),true);
assert.equal(page.scrollTop,4200);
assert.equal(pageEvent({deltaY:100}),false,'Preserve bottom-edge overscroll');
page.scrollHeight=800;
assert.equal(pageEvent({deltaY:-100}),false,'Do not intercept a page without overflow');
stopHome();
assert.equal(detached,true);
console.log('PASS: deep Home return, clamped vertical paint-thread scrolling, nested controls, horizontal/zoom pass-through, native edges and cleanup');
